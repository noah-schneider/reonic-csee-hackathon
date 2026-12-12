package de.pitpath.sitevisit.pipeline.impl;

import com.fasterxml.jackson.databind.JsonNode;
import de.pitpath.sitevisit.ai.AiResponseCache;
import de.pitpath.sitevisit.ai.JsonSchemaBuilder;
import de.pitpath.sitevisit.ai.OpenAiClient;
import de.pitpath.sitevisit.ai.OpenAiClient.ImagePayload;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import de.pitpath.sitevisit.pipeline.spi.PhotoTriageAnalyzer;
import de.pitpath.sitevisit.storage.ImageThumbnailService;
import java.util.*;
import org.springframework.stereotype.Component;

/**
 * Independent per-photo vision analyzer (Stage 2A): never sees transcript text so physical
 * observations remain uncontaminated and can reliably detect speech-vs-photo conflicts.
 */
@Component
public class OpenAiPhotoTriageAnalyzer implements PhotoTriageAnalyzer {

    private static final String PROMPT_VERSION = "photo-triage-v1";

    private final OpenAiClient openAiClient;
    private final OpenAiProperties openAiProperties;
    private final AiResponseCache cache;
    private final ChecklistEngine checklistEngine;
    private final ImageThumbnailService imageService;

    public OpenAiPhotoTriageAnalyzer(
            OpenAiClient openAiClient,
            OpenAiProperties openAiProperties,
            AiResponseCache cache,
            ChecklistEngine checklistEngine,
            ImageThumbnailService imageService
    ) {
        this.openAiClient = openAiClient;
        this.openAiProperties = openAiProperties;
        this.cache = cache;
        this.checklistEngine = checklistEngine;
        this.imageService = imageService;
    }

    @Override
    public PhotoObservation analyzePhoto(
            Checklist checklist,
            PhotoInput photo,
            PixelStats pixelStats,
            TraceContext traceContext
    ) {
        String slotsCatalog = buildImageSlotsPrompt(checklist);
        String systemPrompt = """
                You are an expert renewable-energy site-visit inspector (PV solar, electrical meter cabinets, heat pumps, roofing).
                Analyze ONE site-visit photograph completely independently — report ONLY what is visibly present in this photo.
                Never guess unseen details behind closed doors, obscured displays, or out of frame.

                CRITICAL INSPECTION RULES:
                1. QUALITY DEFECTS: Actively check for motion blur, severe underexposure/darkness, flash glare/reflection hiding numbers or text, a finger/hand blocking part of the frame, or a CLOSED meter cabinet door (cannot inspect interior!). If a defect makes the subject unusable for its purpose (e.g. unreadable meter LCD, closed cabinet door), set usable=false and list the exact defects.
                2. DISTRACTORS: If the photo is unrelated to the home/installation (pet, car, coffee cup, accidental pocket/ground shot), set distractor=true, usable=false, candidatePartIds=[].
                3. ROOF & TILES: Distinguish tile profiles carefully:
                   - Frankfurt pan / double-roman concrete tiles (wavy double-roll profile)
                   - Flat tiles (completely flat modern clay/concrete)
                   - Beaver tail (Biberschwanz — rounded/scalloped overlapping flat shingles)
                   - Hollow pan tile / pantile (single S-curve wave)
                   - Corrugated grey fiber-cement sheets (FLAG AS SUSPECTED ASBESTOS HAZARD!)
                   - Flat bitumen/membrane roof (check for weathering, ponding water, parapet -> tile type Other + flag aging roof).
                   Also note roof obstacles (chimneys, skylights, dormers, satellite dishes, lightning rods, tree shading, existing PV or balcony solar or solar thermal collectors).
                4. METER CABINET & METERS: Check if cabinet is open or closed. Note bakelite/wooden board, Diazed/Neozed screw-in fuses, Ferraris spinning-disk meters, free meter field, DIN-rail breakers, SLS switch, surge protection (SPD). For electricity meters, read the exact meter number and register (1.8.0 consumption vs 2.8.0 feed-in) if legible, and set needsDetailOcr=true for meters, open meter cabinets, house connection boxes (HAK), equipment nameplates, power-of-attorney documents, and roof-tile close-ups.
                5. HEATING & HEAT PUMP: Distinguish hot water storage tank vs combi/instantaneous heater, oil tanks & crumbling fibrous pipe lagging (asbestos risk!), old cast-iron ribbed radiators / single-pipe heating loops, narrow doors/low beams/steep stairs, outdoor clearance to neighbours/windows/lightwells (R290 refrigerant hazard near basement lightwells!), conservatory/retaining wall obstacles, and conduits/pipes blocking a marked wall penetration point.
                6. SLOT MATCHING: Choose candidatePartIds ONLY from the provided CHECKLIST IMAGE SLOTS list that genuinely match this photo (use [] if none fit, or if the photo is a closed cabinet door for an "open cabinet" slot, or unusable/distractor).
                """;

        StringBuilder userText = new StringBuilder();
        userText.append("Photo filename: ").append(photo.filename()).append("\n");
        if (pixelStats != null) {
            userText.append(String.format(Locale.ROOT,
                    "Automated pixel diagnostics: %dx%d, sharpness=%.1f (%s), meanBrightness=%.1f (%s)\n",
                    pixelStats.width(), pixelStats.height(),
                    pixelStats.sharpnessScore(), pixelStats.likelyBlurry() ? "LOW/POSSIBLY BLURRY" : "ok",
                    pixelStats.meanBrightness(), pixelStats.likelyDark() ? "DARK/UNDEREXPOSED" : "ok"
            ));
        }
        userText.append("\nCHECKLIST IMAGE SLOTS (pick matching partId values only):\n").append(slotsCatalog);

        byte[] rawBytes = photo.bytesLoader().get();
        byte[] resized = imageService.resizeForVision(rawBytes, 1400);

        String cacheKey = cache.computeKey(
                pixelStats != null && pixelStats.likelyDuplicateOf() != null ? PROMPT_VERSION + "-independent" : PROMPT_VERSION,
                openAiProperties.visionModel(),
                photo.sha256(),
                cache.computeKey("slots", slotsCatalog)
        );

        JsonNode out = openAiClient.visionJson(
                openAiProperties.visionModel(),
                systemPrompt,
                userText.toString(),
                List.of(new ImagePayload(photo.filename(), photo.contentType(), resized)),
                "high",
                "photo_triage",
                triageSchema(),
                openAiProperties.visionEffort(),
                traceContext,
                "stage2a-photo-triage:" + photo.filename(),
                cacheKey
        );

        return parseObservation(photo, out, pixelStats);
    }

    private PhotoObservation parseObservation(PhotoInput photo, JsonNode node, PixelStats pixelStats) {
        List<String> defects = stringList(node.path("quality_defects"));
        List<String> candidatePartIds = stringList(node.path("candidate_part_ids"));
        List<String> facts = stringList(node.path("visual_facts"));
        List<String> hazards = stringList(node.path("hazards"));
        List<OcrReading> ocr = new ArrayList<>();
        if (node.path("ocr_readings").isArray()) {
            for (JsonNode r : node.path("ocr_readings")) {
                ocr.add(new OcrReading(
                        r.path("field").asText(""),
                        r.path("value").asText(""),
                        r.path("legible").asBoolean(false),
                        r.path("confidence").asDouble(0.5)
                ));
            }
        }
        boolean distractor = node.path("distractor").asBoolean(false);
        boolean usable = !distractor && node.path("usable").asBoolean(true);
        // A cycling meter can change one digit without changing the perceptual hash.
        String dupOf = pixelStats != null && pixelStats.exactDuplicate() ? pixelStats.likelyDuplicateOf() : null;

        return new PhotoObservation(
                photo.filename(),
                photo.sha256(),
                usable,
                null,
                distractor,
                dupOf,
                defects,
                node.path("subject_category").asText("other"),
                usable ? candidatePartIds : List.of(),
                node.path("summary").asText(""),
                facts,
                ocr,
                hazards,
                usable && node.path("needs_detail_ocr").asBoolean(false),
                clamp01(node.path("confidence").asDouble(0.75)),
                pixelStats
        );
    }

    private String buildImageSlotsPrompt(Checklist checklist) {
        StringBuilder sb = new StringBuilder();
        for (IndexedItem idx : checklistEngine.indexAllItems(checklist)) {
            if (!"Image".equals(idx.item().type())) continue;
            for (ChecklistPart part : idx.item().safeParts()) {
                sb.append("- partId=").append(part.id())
                        .append(" | block=").append(idx.blockName())
                        .append(" | item=").append(idx.item().title())
                        .append(" | slot=").append(part.displayLabel());
                if (part.description() != null && !part.description().isBlank()) {
                    sb.append(" | hint=").append(part.description().replace('\n', ' '));
                }
                sb.append("\n");
            }
        }
        return sb.toString();
    }

    private Map<String, Object> triageSchema() {
        Map<String, Object> ocrItem = JsonSchemaBuilder.obj()
                .prop("field", JsonSchemaBuilder.str())
                .prop("value", JsonSchemaBuilder.str())
                .prop("legible", JsonSchemaBuilder.bool())
                .prop("confidence", JsonSchemaBuilder.number())
                .build();

        return JsonSchemaBuilder.obj()
                .prop("usable", JsonSchemaBuilder.bool())
                .prop("distractor", JsonSchemaBuilder.bool())
                .prop("quality_defects", JsonSchemaBuilder.array(JsonSchemaBuilder.str()))
                .prop("subject_category", JsonSchemaBuilder.str())
                .prop("candidate_part_ids", JsonSchemaBuilder.array(JsonSchemaBuilder.str()))
                .prop("summary", JsonSchemaBuilder.str())
                .prop("visual_facts", JsonSchemaBuilder.array(JsonSchemaBuilder.str()))
                .prop("ocr_readings", JsonSchemaBuilder.array(ocrItem))
                .prop("hazards", JsonSchemaBuilder.array(JsonSchemaBuilder.str()))
                .prop("needs_detail_ocr", JsonSchemaBuilder.bool())
                .prop("confidence", JsonSchemaBuilder.number())
                .build();
    }

    private List<String> stringList(JsonNode arrayNode) {
        if (arrayNode == null || !arrayNode.isArray()) return List.of();
        List<String> out = new ArrayList<>();
        for (JsonNode n : arrayNode) {
            String s = n.asText("").trim();
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    private double clamp01(double v) {
        return Math.max(0.0, Math.min(1.0, v));
    }
}
