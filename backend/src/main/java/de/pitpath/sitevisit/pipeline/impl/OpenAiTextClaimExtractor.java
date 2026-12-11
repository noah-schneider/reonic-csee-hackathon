package de.pitpath.sitevisit.pipeline.impl;

import com.fasterxml.jackson.databind.JsonNode;
import de.pitpath.sitevisit.ai.AiResponseCache;
import de.pitpath.sitevisit.ai.JsonSchemaBuilder;
import de.pitpath.sitevisit.ai.OpenAiClient;
import de.pitpath.sitevisit.checklist.ChecklistModels.Checklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.ChecklistBlock;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.observability.PipelineTracer;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import de.pitpath.sitevisit.pipeline.spi.TextClaimExtractor;
import de.pitpath.sitevisit.terminology.TerminologyService;
import de.pitpath.sitevisit.terminology.TerminologyService.TerminologyMatchResult;
import java.util.*;
import org.springframework.stereotype.Component;

/**
 * Stage 3: Terminology-grounded text claim, scope, revision & verbatim-quote extractor.
 * Processes transcript segments AND extra text sources (follow-up emails, voice notes, competitor quotes).
 */
@Component
public class OpenAiTextClaimExtractor implements TextClaimExtractor {

    private static final String PROMPT_VERSION = "text-extract-v1";

    private final OpenAiClient openAiClient;
    private final OpenAiProperties openAiProperties;
    private final AiResponseCache cache;
    private final TerminologyService terminologyService;
    private final PipelineTracer tracer;

    public OpenAiTextClaimExtractor(
            OpenAiClient openAiClient,
            OpenAiProperties openAiProperties,
            AiResponseCache cache,
            TerminologyService terminologyService,
            PipelineTracer tracer
    ) {
        this.openAiClient = openAiClient;
        this.openAiProperties = openAiProperties;
        this.cache = cache;
        this.terminologyService = terminologyService;
        this.tracer = tracer;
    }

    @Override
    public String strategyName() {
        return "openai";
    }

    @Override
    public TextExtractionResult extract(
            Checklist checklist,
            TranscriptDocument transcript,
            List<ExtraDocument> extraDocuments,
            TraceContext traceContext
    ) {
        TraceContext span = tracer.startSpan(
                traceContext,
                "stage-3-text-extraction",
                Map.of(
                        "segmentCount", transcript != null ? transcript.safeSegments().size() : 0,
                        "extraDocCount", extraDocuments != null ? extraDocuments.size() : 0
                ),
                Map.of("strategy", strategyName())
        );

        try {
            String formattedTranscript = formatTranscript(transcript);
            String formattedExtras = formatExtras(extraDocuments);
            String combinedText = formattedTranscript + "\n" + formattedExtras;
            if (combinedText.isBlank()) {
                TextExtractionResult empty = new TextExtractionResult(List.of(), Map.of(), List.of(), List.of(), Map.of());
                tracer.finishSpan(span, Map.of("claims", 0), "DEFAULT", "no_text_sources", Map.of());
                return empty;
            }

            TerminologyMatchResult termMatch = terminologyService.analyzeText(combinedText);
            String glossary = terminologyService.buildPromptGlossary(termMatch);
            String blocksSummary = describeBlocks(checklist);

            String systemPrompt = """
                    You are an expert renewable-energy site-visit analyst extracting structured facts from a consultation transcript and any supplementary written sources (follow-up emails, consultant voice notes, forwarded quotes).

                    STRICT EXTRACTION & GROUNDING RULES:
                    1. VERBATIM QUOTES ONLY: Every claim MUST cite either:
                       - source_type="transcript", segment=<exact 0-based integer index shown as [idx]>, file=null, quote=<EXACT contiguous verbatim substring copied character-for-character from that segment's text>
                       - source_type="extra", segment=null, file=<exact path shown as extra/...>, quote=<EXACT contiguous verbatim substring copied character-for-character from that document>.
                       NEVER paraphrase or combine across segments into one quote.
                    2. SCOPE DETECTION: For every checklist block listed, decide whether the customer is actually pursuing that block's scope ("in_scope" vs "out_of_scope"). For example, if the visit is PV-only and the customer explicitly is NOT getting a heat pump, mark Heat Pump blocks out_of_scope (and vice versa). If both are discussed as active project scope, mark both in_scope.
                    3. REVISIONS & CHANGES OF MIND: If speakers disagree or revise an earlier statement (e.g. changing desired kWp, timeline, smart energy management, or competing offer later in the conversation), extract both claims and mark the earlier superseded claim with superseded_by_later_statement=true so the final consensus wins.
                    4. AMBIGUOUS LAYPERSON TERMS: If a homeowner uses ambiguous everyday wording (e.g. "Speicher", "fuse box", "solar panels", "heater"), preserve what they said and set uses_ambiguous_term=true so downstream synthesis verifies it against photos instead of guessing.
                    5. UNDECIDED / OPEN TOPICS: If a topic is explicitly raised and left undecided (e.g. § 14a Module 1 vs 2, EEBUS vs relay, probate inheritance ownership, missing details), extract it with undecided=true.
                    6. IMPLIED HAZARDS & DETAILS: Capture subtle mentions such as "heritage office" (listed building), "old corrugated panels" (suspected asbestos), "connection box in the neighbour's cellar", "35 A fuse", "cast-iron radiators / single-pipe loop", "oil tank / fibrous lagging", "narrow door / low beam / steep stairs", "lightning protection", "party wall", "date of birth", "meter numbers", "existing balcony PV / solar thermal", "wallbox".
                    """;

            String userPrompt = "CHECKLIST BLOCKS:\n" + blocksSummary
                    + "\n" + glossary
                    + "\nTRANSCRIPT (0-based segment indices):\n" + formattedTranscript
                    + (formattedExtras.isBlank() ? "" : "\nEXTRA SOURCES:\n" + formattedExtras);

            String cacheKey = cache.computeKey(
                    PROMPT_VERSION,
                    openAiProperties.textModel(),
                    blocksSummary,
                    combinedText
            );

            JsonNode out = openAiClient.chatJson(
                    openAiProperties.textModel(),
                    systemPrompt,
                    userPrompt,
                    "text_claim_extraction",
                    extractionSchema(),
                    openAiProperties.reasoningEffort(),
                    span,
                    "stage3-text-extraction",
                    cacheKey
            );

            TextExtractionResult result = parseResult(out, termMatch.ambiguousTerms());
            tracer.finishSpan(
                    span,
                    Map.of(
                            "claimsExtracted", result.claims().size(),
                            "hazardsMentioned", result.mentionedHazards().size(),
                            "ambiguousTerms", result.ambiguousTermsDetected().size()
                    ),
                    "DEFAULT", null, Map.of()
            );
            return result;
        } catch (Exception e) {
            tracer.finishSpan(span, null, "ERROR", e.getMessage(), Map.of());
            throw new IllegalStateException("Text extraction stage failed: " + e.getMessage(), e);
        }
    }

    private TextExtractionResult parseResult(JsonNode out, Map<String, List<String>> ambiguousTerms) {
        List<BlockScopeDecision> scopes = new ArrayList<>();
        if (out.path("block_scopes").isArray()) {
            for (JsonNode n : out.path("block_scopes")) {
                scopes.add(new BlockScopeDecision(
                        n.path("block_name").asText(""),
                        n.path("scope").asText("in_scope"),
                        n.path("reason").asText("")
                ));
            }
        }
        Map<String, String> roles = new LinkedHashMap<>();
        if (out.path("speaker_roles").isArray()) {
            for (JsonNode n : out.path("speaker_roles")) {
                roles.put(n.path("speaker").asText(""), n.path("role").asText(""));
            }
        }
        List<TextClaim> claims = new ArrayList<>();
        if (out.path("claims").isArray()) {
            for (JsonNode n : out.path("claims")) {
                Integer seg = n.hasNonNull("segment") ? n.get("segment").asInt() : null;
                String file = n.hasNonNull("file") ? n.get("file").asText() : null;
                claims.add(new TextClaim(
                        n.path("topic").asText(""),
                        n.path("claim").asText(""),
                        n.path("speaker_role").asText(""),
                        n.path("source_type").asText("transcript"),
                        seg,
                        file,
                        n.path("quote").asText(""),
                        n.path("superseded_by_later_statement").asBoolean(false),
                        n.path("uses_ambiguous_term").asBoolean(false),
                        n.path("undecided").asBoolean(false)
                ));
            }
        }
        List<String> hazards = new ArrayList<>();
        if (out.path("mentioned_hazards").isArray()) {
            for (JsonNode n : out.path("mentioned_hazards")) {
                String s = n.asText("").trim();
                if (!s.isEmpty()) hazards.add(s);
            }
        }
        return new TextExtractionResult(scopes, roles, claims, hazards, ambiguousTerms);
    }

    private String formatTranscript(TranscriptDocument transcript) {
        if (transcript == null || transcript.safeSegments().isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        List<TranscriptSegment> segs = transcript.safeSegments();
        for (int i = 0; i < segs.size(); i++) {
            TranscriptSegment s = segs.get(i);
            sb.append("[").append(i).append("] ")
                    .append(String.format(Locale.ROOT, "(%.0fs) ", s.timeSeconds()))
                    .append(s.speaker() != null ? s.speaker() : "Speaker")
                    .append(": ")
                    .append(s.text())
                    .append("\n");
        }
        return sb.toString();
    }

    private String formatExtras(List<ExtraDocument> extras) {
        if (extras == null || extras.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (ExtraDocument doc : extras) {
            String path = doc.filename().startsWith("extra/") ? doc.filename() : "extra/" + doc.filename();
            sb.append("=== ").append(path).append(" (").append(doc.sourceKind()).append(") ===\n")
                    .append(doc.text()).append("\n\n");
        }
        return sb.toString();
    }

    private String describeBlocks(Checklist checklist) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < checklist.blocks().size(); i++) {
            ChecklistBlock b = checklist.blocks().get(i);
            sb.append("Block ").append(i).append(": ").append(b.name()).append(" (segments: ");
            if (b.segments() != null) {
                sb.append(String.join(", ", b.segments().stream().map(s -> s.name() == null ? "" : s.name()).toList()));
            }
            sb.append(")\n");
        }
        return sb.toString();
    }

    private Map<String, Object> extractionSchema() {
        Map<String, Object> scopeObj = JsonSchemaBuilder.obj()
                .prop("block_name", JsonSchemaBuilder.str())
                .prop("scope", JsonSchemaBuilder.strEnum("in_scope", "out_of_scope", "unclear"))
                .prop("reason", JsonSchemaBuilder.str())
                .build();

        Map<String, Object> roleObj = JsonSchemaBuilder.obj()
                .prop("speaker", JsonSchemaBuilder.str())
                .prop("role", JsonSchemaBuilder.str())
                .build();

        Map<String, Object> claimObj = JsonSchemaBuilder.obj()
                .prop("topic", JsonSchemaBuilder.str())
                .prop("claim", JsonSchemaBuilder.str())
                .prop("speaker_role", JsonSchemaBuilder.str())
                .prop("source_type", JsonSchemaBuilder.strEnum("transcript", "extra"))
                .prop("segment", JsonSchemaBuilder.nullableInteger())
                .prop("file", JsonSchemaBuilder.nullableStr())
                .prop("quote", JsonSchemaBuilder.str())
                .prop("superseded_by_later_statement", JsonSchemaBuilder.bool())
                .prop("uses_ambiguous_term", JsonSchemaBuilder.bool())
                .prop("undecided", JsonSchemaBuilder.bool())
                .build();

        return JsonSchemaBuilder.obj()
                .prop("block_scopes", JsonSchemaBuilder.array(scopeObj))
                .prop("speaker_roles", JsonSchemaBuilder.array(roleObj))
                .prop("claims", JsonSchemaBuilder.array(claimObj))
                .prop("mentioned_hazards", JsonSchemaBuilder.array(JsonSchemaBuilder.str()))
                .build();
    }
}
