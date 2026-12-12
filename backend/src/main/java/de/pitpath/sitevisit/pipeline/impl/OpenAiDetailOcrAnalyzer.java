package de.pitpath.sitevisit.pipeline.impl;

import com.fasterxml.jackson.databind.JsonNode;
import de.pitpath.sitevisit.ai.AiResponseCache;
import de.pitpath.sitevisit.ai.JsonSchemaBuilder;
import de.pitpath.sitevisit.ai.OpenAiClient;
import de.pitpath.sitevisit.ai.OpenAiClient.ImagePayload;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.OcrReading;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoInput;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoObservation;
import de.pitpath.sitevisit.pipeline.spi.DetailOcrAnalyzer;
import java.util.*;
import org.springframework.stereotype.Component;

/**
 * Targeted Stage 2B high-detail OCR & close-inspection pass on full-resolution original images
 * (meters 1.8.0 / 2.8.0, inverter/boiler nameplates, power-of-attorney forms, open cabinets, roof tiles).
 */
@Component
public class OpenAiDetailOcrAnalyzer implements DetailOcrAnalyzer {

    private static final String PROMPT_VERSION = "detail-ocr-v1";

    private final OpenAiClient openAiClient;
    private final OpenAiProperties openAiProperties;
    private final AiResponseCache cache;

    public OpenAiDetailOcrAnalyzer(
            OpenAiClient openAiClient,
            OpenAiProperties openAiProperties,
            AiResponseCache cache
    ) {
        this.openAiClient = openAiClient;
        this.openAiProperties = openAiProperties;
        this.cache = cache;
    }

    @Override
    public PhotoObservation refineWithDetailPass(
            PhotoInput photo,
            PhotoObservation initial,
            String focusedReason,
            TraceContext traceContext
    ) {
        String systemPrompt = """
                You are performing a high-precision second-pass OCR and physical detail audit on a full-resolution site-visit photo.
                Verify EVERY character, digit, serial number, register code (1.8.0 vs 2.8.0), fuse rating (e.g. 35A/63A),
                signature / IBAN / BIC completeness on forms, fuse type (Diazed screw-in vs DIN-rail breakers), and roof tile geometry.

                STRICT TRUSTWORTHINESS RULES:
                - Read alphanumeric identifiers (meter numbers like 1EMH0048291734, serials, OBIS codes, kWh readings) character by character.
                - If glare, motion blur, finger obstruction, or darkness makes any digit genuinely unreadable, set legible=false and explain WHY in quality_defects — NEVER hallucinate missing digits.
                - For power-of-attorney forms, explicitly check whether IBAN, BIC, date, and all required signatures are filled in or blank.
                - For roof tiles, confirm exact tile profile (Frankfurt pan double-roll, flat tile, beaver tail rounded shingle, hollow pan tile, corrugated fiber cement / suspected asbestos, flat bitumen roof).
                """;

        String userPrompt = "Photo: " + photo.filename()
                + "\nSubject category: " + initial.subjectCategory()
                + "\nFocus reason: " + focusedReason
                + "\nInitial summary: " + initial.summary();

        byte[] fullResBytes = photo.bytesLoader().get();
        String cacheKey = cache.computeKey(
                PROMPT_VERSION,
                openAiProperties.ocrModel(),
                photo.sha256(),
                focusedReason
        );

        JsonNode out = openAiClient.visionJson(
                openAiProperties.ocrModel(),
                systemPrompt,
                userPrompt,
                List.of(new ImagePayload(photo.filename(), photo.contentType(), fullResBytes)),
                "high",
                "photo_detail_ocr",
                detailSchema(),
                openAiProperties.ocrEffort(),
                traceContext,
                "stage2b-detail-ocr:" + photo.filename(),
                cacheKey
        );

        List<OcrReading> verifiedOcr = new ArrayList<>();
        if (out.path("ocr_readings").isArray()) {
            for (JsonNode r : out.path("ocr_readings")) {
                verifiedOcr.add(new OcrReading(
                        r.path("field").asText(""),
                        r.path("value").asText(""),
                        r.path("legible").asBoolean(false),
                        r.path("confidence").asDouble(0.8)
                ));
            }
        }
        Set<String> mergedFacts = new LinkedHashSet<>(initial.visualFacts());
        if (out.path("verified_facts").isArray()) {
            out.path("verified_facts").forEach(n -> {
                String s = n.asText("").trim();
                if (!s.isEmpty()) mergedFacts.add(s);
            });
        }
        Set<String> mergedHazards = new LinkedHashSet<>(initial.hazards());
        if (out.path("hazards").isArray()) {
            out.path("hazards").forEach(n -> {
                String s = n.asText("").trim();
                if (!s.isEmpty()) mergedHazards.add(s);
            });
        }
        Set<String> mergedDefects = new LinkedHashSet<>(initial.qualityDefects());
        if (out.path("quality_defects").isArray()) {
            out.path("quality_defects").forEach(n -> {
                String s = n.asText("").trim();
                if (!s.isEmpty()) mergedDefects.add(s);
            });
        }
        // A cabinet overview or tile close-up can be useful even when there is no text to read.
        boolean readable = out.path("usable_for_reading").asBoolean(false);

        return new PhotoObservation(
                initial.filename(),
                initial.sha256(),
                initial.usable(),
                readable,
                initial.distractor(),
                initial.duplicateOf(),
                List.copyOf(mergedDefects),
                initial.subjectCategory(),
                initial.candidatePartIds(),
                initial.summary(),
                List.copyOf(mergedFacts),
                readable ? List.copyOf(verifiedOcr) : List.of(),
                List.copyOf(mergedHazards),
                false,
                initial.confidence(),
                initial.pixelStats()
        );
    }

    private Map<String, Object> detailSchema() {
        Map<String, Object> ocrItem = JsonSchemaBuilder.obj()
                .prop("field", JsonSchemaBuilder.str())
                .prop("value", JsonSchemaBuilder.str())
                .prop("legible", JsonSchemaBuilder.bool())
                .prop("confidence", JsonSchemaBuilder.number())
                .build();

        return JsonSchemaBuilder.obj()
                .prop("usable_for_reading", JsonSchemaBuilder.bool())
                .prop("quality_defects", JsonSchemaBuilder.array(JsonSchemaBuilder.str()))
                .prop("ocr_readings", JsonSchemaBuilder.array(ocrItem))
                .prop("verified_facts", JsonSchemaBuilder.array(JsonSchemaBuilder.str()))
                .prop("hazards", JsonSchemaBuilder.array(JsonSchemaBuilder.str()))
                .prop("confidence", JsonSchemaBuilder.number())
                .build();
    }
}
