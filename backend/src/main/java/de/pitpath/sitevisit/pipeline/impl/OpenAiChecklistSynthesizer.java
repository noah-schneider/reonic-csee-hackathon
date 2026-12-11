package de.pitpath.sitevisit.pipeline.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.ai.AiResponseCache;
import de.pitpath.sitevisit.ai.JsonSchemaBuilder;
import de.pitpath.sitevisit.ai.OpenAiClient;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.*;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.config.PipelineProperties;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.observability.PipelineTracer;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import de.pitpath.sitevisit.pipeline.spi.ChecklistSynthesizer;
import java.util.*;
import java.util.concurrent.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Stage 4: Block-partitioned parallel synthesis + cross-block conflict/hazard reconciliation.
 * Works on ANY Reonic checklist template (template-driven, no hardcoded item UUIDs).
 */
@Component
public class OpenAiChecklistSynthesizer implements ChecklistSynthesizer {

    private static final Logger log = LoggerFactory.getLogger(OpenAiChecklistSynthesizer.class);
    private static final String PROMPT_VERSION = "synthesis-v1";

    private final OpenAiClient openAiClient;
    private final OpenAiProperties openAiProperties;
    private final PipelineProperties pipelineProperties;
    private final AiResponseCache cache;
    private final ChecklistEngine checklistEngine;
    private final ObjectMapper objectMapper;
    private final PipelineTracer tracer;

    public OpenAiChecklistSynthesizer(
            OpenAiClient openAiClient,
            OpenAiProperties openAiProperties,
            PipelineProperties pipelineProperties,
            AiResponseCache cache,
            ChecklistEngine checklistEngine,
            ObjectMapper objectMapper,
            PipelineTracer tracer
    ) {
        this.openAiClient = openAiClient;
        this.openAiProperties = openAiProperties;
        this.pipelineProperties = pipelineProperties;
        this.cache = cache;
        this.checklistEngine = checklistEngine;
        this.objectMapper = objectMapper;
        this.tracer = tracer;
    }

    @Override
    public String strategyName() {
        return "openai";
    }

    @Override
    public FilledChecklist synthesize(SynthesisContext ctx) {
        TraceContext stageSpan = tracer.startSpan(
                ctx.traceContext(),
                "stage-4-checklist-synthesis",
                Map.of(
                        "blockCount", ctx.checklist().blocks().size(),
                        "photoObsCount", ctx.imageResult().observations().size(),
                        "claimCount", ctx.textResult().claims().size()
                ),
                Map.of("strategy", strategyName())
        );

        try {
            String evidenceBundle = buildEvidenceBundle(ctx);
            List<ChecklistBlock> blocks = ctx.checklist().blocks();
            Map<Integer, BlockSynthesisOutput> perBlock = new ConcurrentHashMap<>();
            Semaphore semaphore = new Semaphore(pipelineProperties.maxSynthesisConcurrency());

            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<?>> futures = new ArrayList<>();
                for (int bi = 0; bi < blocks.size(); bi++) {
                    final int blockIdx = bi;
                    final ChecklistBlock block = blocks.get(bi);
                    futures.add(executor.submit(() -> {
                        try {
                            semaphore.acquire();
                            try {
                                BlockSynthesisOutput blockOut = synthesizeBlock(blockIdx, block, evidenceBundle, ctx, stageSpan);
                                perBlock.put(blockIdx, blockOut);
                                int pct = 58 + (int) Math.round(((perBlock.size()) * 27.0) / Math.max(1, blocks.size()));
                                emit(ctx, "synthesis", "running", pct, "Synthesized block: " + block.name());
                            } finally {
                                semaphore.release();
                            }
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException("Interrupted during block synthesis", ie);
                        }
                    }));
                }
                for (Future<?> f : futures) {
                    f.get();
                }
            }

            Map<String, FilledItem> mergedItems = new LinkedHashMap<>();
            List<ChecklistFlag> rawFlags = new ArrayList<>();
            for (int bi = 0; bi < blocks.size(); bi++) {
                BlockSynthesisOutput bo = perBlock.get(bi);
                if (bo == null) continue;
                mergedItems.putAll(bo.items());
                rawFlags.addAll(bo.flags());
            }

            // Cross-block reconciliation & flag deduplication
            List<ChecklistFlag> finalFlags = reconcileFlags(rawFlags, ctx, stageSpan);

            tracer.finishSpan(
                    stageSpan,
                    Map.of("itemsFilled", mergedItems.size(), "flags", finalFlags.size()),
                    "DEFAULT", null, Map.of()
            );
            return new FilledChecklist(mergedItems, finalFlags);
        } catch (Exception e) {
            tracer.finishSpan(stageSpan, null, "ERROR", e.getMessage(), Map.of());
            throw new IllegalStateException("Checklist synthesis stage failed: " + e.getMessage(), e);
        }
    }

    private BlockSynthesisOutput synthesizeBlock(
            int blockIndex,
            ChecklistBlock block,
            String evidenceBundle,
            SynthesisContext ctx,
            TraceContext parentSpan
    ) {
        List<ChecklistItem> fillable = new ArrayList<>();
        if (block.segments() != null) {
            for (ChecklistSegment seg : block.segments()) {
                if (seg.items() == null) continue;
                for (ChecklistItem it : seg.items()) {
                    if (it.isFillable()) fillable.add(it);
                }
            }
        }
        if (fillable.isEmpty()) {
            return new BlockSynthesisOutput(Map.of(), List.of());
        }

        String blockPromptSpec = buildBlockSpec(blockIndex, block);
        String systemPrompt = """
                You are an expert Reonic renewable-energy planner filling out one block of a site-visit checklist from independent photo observations and extracted text claims.

                STRICT TRUSTWORTHINESS & DOMAIN RULES:
                1. OUTPUT EVERY FILLABLE ITEM in this block (never fill Signature, Title, or Description items).
                2. VALUE FORMATS BY ITEM TYPE:
                   - Radio: set radio_value = EXACT option partId (UUID from the options list), or null if missing/not_applicable/undecided.
                   - Checkbox: set checkbox_values = array of EXACT option partIds (UUIDs from the options list), or [] if none.
                   - Freetext: set freetext_value = concise factual text grounded in evidence, or null if missing/not_applicable.
                   - Image: set image_slots = array of { part_id, files } using ONLY valid slot part_ids and ONLY existing usable, non-distractor, non-duplicate photo filenames. Respect maxAttachments! Never place a closed cabinet door photo into an open-cabinet slot, and never place unreadable/blurry/glare-ruined shots into a slot requiring readable meter numbers.
                3. STATUS RULES:
                   - "not_applicable": use when this entire block is out of scope for the visit (check BLOCK SCOPES), OR when an item asks for photos/details of something confirmed absent (e.g. no solar thermal, no existing PV).
                   - "conflict": use when a clear photo contradicts a spoken claim (e.g. homeowner says instantaneous heater but photo shows hot water tank; says flat tiles but photo shows Frankfurt pan; says modernized cabinet but photo shows bakelite/Diazed fuses; says no PV but photo shows balcony solar; says meter number X from an old bill but sharp meter photo shows Y; says neighbours are far but photo shows ~3m clearance). ALWAYS pick the value supported by the PHOTO, include BOTH the photo and transcript evidence, and clearly explain the disagreement in note AND emit a flag!
                   - "needs_human": use when a topic was raised and explicitly left undecided (e.g. § 14a Module 1 vs 2, probate ownership), OR when a required photo is unusable/unreadable/closed door, OR when an ambiguous term cannot be resolved.
                   - "missing": use when genuinely never mentioned and no usable photo exists. NEVER invent answers!
                   - "filled": use when clearly established by photo, transcript, or extra source.
                4. PHOTO QUALITY CHECK ITEM (if present in this block):
                   - Check ALL relevant photos for blur, flash glare, finger in frame, darkness/underexposure, closed cabinet door, or insufficient angles. Only select checkboxes that actually pass! If photos fail quality criteria, mark conflict/needs_human or leave failed checkboxes unchecked and explain in note + flag.
                5. EVIDENCE GROUNDING:
                   - Every filled/conflict/needs_human item MUST cite concrete evidence:
                     - Photo: { type: "photo", file: "<exact filename>", segment: null, quote: null }
                     - Transcript: { type: "transcript", file: null, segment: <exact 0-based index>, quote: "<exact verbatim quote from extracted claims>" }
                     - Extra source: { type: "transcript", file: "extra/<filename>", segment: null, quote: "<exact verbatim quote>" }
                   - When both photo and transcript support an answer, include both!
                6. REVISIONS: Ignore claims marked supersededByLaterStatement=true in favor of the final consensus.
                7. FLAGS: Emit high/medium/low flags for every overlooked hazard (suspected asbestos corrugated roof, old bakelite/Diazed meter cabinet needing replacement, insufficient main fuse 35A for PV+HP+wallbox, narrow passage/low beam blocking HP indoor unit, R290 unit near lightwell/window, aging flat roof ponding, cast-iron single-pipe radiators at high flow temp, obstructed wall penetration, chimney/tree shading, party-wall fire clearance, oil tank/fibrous pipe lagging, lightning protection), every photo-vs-speech conflict, and critical missing/unusable photos.
                """;

        String userPrompt = "BLOCK TO FILL (Block " + blockIndex + ": " + block.name() + "):\n"
                + blockPromptSpec
                + "\n\nVISIT EVIDENCE BUNDLE:\n"
                + evidenceBundle;

        String cacheKey = cache.computeKey(
                PROMPT_VERSION,
                openAiProperties.textModel(),
                blockPromptSpec,
                evidenceBundle
        );

        JsonNode out = openAiClient.chatJson(
                openAiProperties.textModel(),
                systemPrompt,
                userPrompt,
                "block_synthesis_" + blockIndex,
                blockSynthesisSchema(),
                openAiProperties.reasoningEffort(),
                parentSpan,
                "stage4-synthesize-block-" + blockIndex + ":" + block.name(),
                cacheKey
        );

        Map<String, ChecklistItem> itemMap = new LinkedHashMap<>();
        for (ChecklistItem it : fillable) {
            itemMap.put(it.id(), it);
        }

        Map<String, FilledItem> items = new LinkedHashMap<>();
        if (out.path("items").isArray()) {
            for (JsonNode n : out.path("items")) {
                String itemId = n.path("item_id").asText("");
                ChecklistItem def = itemMap.get(itemId);
                if (def == null) continue;
                items.put(itemId, parseFilledItem(def, n));
            }
        }

        List<ChecklistFlag> flags = new ArrayList<>();
        if (out.path("flags").isArray()) {
            for (JsonNode f : out.path("flags")) {
                String text = f.path("text").asText("").trim();
                if (!text.isEmpty()) {
                    flags.add(new ChecklistFlag(f.path("level").asText("medium"), text));
                }
            }
        }

        return new BlockSynthesisOutput(items, flags);
    }

    @Override
    public FilledItem repairItem(
            ChecklistItem item,
            FilledItem invalidItem,
            List<String> validationErrors,
            SynthesisContext ctx,
            TraceContext traceContext
    ) {
        String systemPrompt = """
                You are repairing ONE invalid checklist item output so it strictly conforms to the checklist schema and evidence rules.
                Only pick valid option partIds / image slot partIds / existing photo filenames. Never invent facts or quotes.
                If the evidence does not support a valid value, set status="needs_human" and value=null with a brief note.
                """;
        String userPrompt = "ITEM DEFINITION:\n" + describeSingleItem(item)
                + "\n\nCURRENT INVALID OUTPUT:\n" + safeJson(invalidItem)
                + "\n\nVALIDATION ERRORS TO FIX:\n- " + String.join("\n- ", validationErrors)
                + "\n\nAVAILABLE PHOTO FILENAMES:\n" + ctx.imageResult().observations().stream()
                .map(PhotoObservation::filename).toList();

        JsonNode out = openAiClient.chatJson(
                openAiProperties.textModel(),
                systemPrompt,
                userPrompt,
                "repair_single_item",
                singleItemSchema(),
                "low",
                traceContext,
                "stage5-repair-item:" + item.id(),
                null
        );
        return parseFilledItem(item, out);
    }

    private List<ChecklistFlag> reconcileFlags(
            List<ChecklistFlag> rawFlags,
            SynthesisContext ctx,
            TraceContext parentSpan
    ) {
        // Also fold in any photo hazards not already mentioned in rawFlags
        Map<String, ChecklistFlag> dedup = new LinkedHashMap<>();
        for (ChecklistFlag f : rawFlags) {
            String key = f.text().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim();
            dedup.putIfAbsent(key, f);
        }
        List<ChecklistFlag> combined = new ArrayList<>(dedup.values());
        if (combined.size() <= 10) {
            return sortFlags(combined);
        }

        // Consolidate verbose duplicate flags across blocks via a fast text pass
        try {
            String systemPrompt = """
                    Deduplicate and prioritize these site-visit checklist flags into a crisp list of at most 10 flags.
                    Preserve EVERY distinct safety/technical hazard (asbestos, old meter cabinet, 35A fuse, narrow passage, R290 lightwell, flat roof ponding, cast-iron single-pipe radiators, obstructed wall penetration, oil tank/lagging, shading, lightning protection), every conflict, and major missing evidence.
                    """;
            String userPrompt = safeJson(combined);
            String cacheKey = cache.computeKey("reconcile-flags-v1", openAiProperties.textModel(), userPrompt);
            JsonNode out = openAiClient.chatJson(
                    openAiProperties.textModel(),
                    systemPrompt,
                    userPrompt,
                    "reconcile_flags",
                    JsonSchemaBuilder.obj()
                            .prop("flags", JsonSchemaBuilder.array(flagSchema()))
                            .build(),
                    "low",
                    parentSpan,
                    "stage4b-reconcile-flags",
                    cacheKey
            );
            List<ChecklistFlag> consolidated = new ArrayList<>();
            if (out.path("flags").isArray()) {
                for (JsonNode f : out.path("flags")) {
                    String txt = f.path("text").asText("").trim();
                    if (!txt.isEmpty()) {
                        consolidated.add(new ChecklistFlag(f.path("level").asText("medium"), txt));
                    }
                }
            }
            if (!consolidated.isEmpty()) {
                return sortFlags(consolidated);
            }
        } catch (Exception e) {
            log.warn("Flag reconciliation fallback to deterministic dedup: {}", e.getMessage());
        }
        return sortFlags(combined);
    }

    private List<ChecklistFlag> sortFlags(List<ChecklistFlag> flags) {
        Map<String, Integer> rank = Map.of("high", 0, "medium", 1, "low", 2);
        return flags.stream()
                .sorted(Comparator.comparingInt(f -> rank.getOrDefault(f.level().toLowerCase(Locale.ROOT), 1)))
                .toList();
    }

    private FilledItem parseFilledItem(ChecklistItem def, JsonNode n) {
        FillStatus status = FillStatus.fromWire(n.path("status").asText("missing"));
        double confidence = Math.max(0.0, Math.min(1.0, n.path("confidence").asDouble(0.5)));
        String note = n.hasNonNull("note") && !n.get("note").asText().isBlank() ? n.get("note").asText() : null;

        List<Evidence> evidence = new ArrayList<>();
        if (n.path("evidence").isArray()) {
            for (JsonNode ev : n.path("evidence")) {
                String type = ev.path("type").asText("");
                String file = ev.hasNonNull("file") && !ev.get("file").asText().isBlank() ? ev.get("file").asText() : null;
                Integer seg = ev.hasNonNull("segment") ? ev.get("segment").asInt() : null;
                String quote = ev.hasNonNull("quote") && !ev.get("quote").asText().isBlank() ? ev.get("quote").asText() : null;
                if ("photo".equals(type) && file != null) {
                    evidence.add(Evidence.photo(file));
                } else if ("transcript".equals(type) && (seg != null || file != null)) {
                    evidence.add(new Evidence("transcript", file, seg, quote));
                }
            }
        }

        Object value = null;
        if (status != FillStatus.NOT_APPLICABLE && status != FillStatus.MISSING) {
            switch (def.type()) {
                case "Radio" -> {
                    if (n.hasNonNull("radio_value") && !n.get("radio_value").asText().isBlank()) {
                        value = n.get("radio_value").asText();
                    }
                }
                case "Checkbox" -> {
                    List<String> selected = new ArrayList<>();
                    if (n.path("checkbox_values").isArray()) {
                        for (JsonNode c : n.path("checkbox_values")) {
                            String v = c.asText("").trim();
                            if (!v.isEmpty()) selected.add(v);
                        }
                    }
                    if (!selected.isEmpty()) value = selected;
                }
                case "Freetext" -> {
                    if (n.hasNonNull("freetext_value") && !n.get("freetext_value").asText().isBlank()) {
                        value = n.get("freetext_value").asText().trim();
                    }
                }
                case "Image" -> {
                    Map<String, List<String>> slots = new LinkedHashMap<>();
                    if (n.path("image_slots").isArray()) {
                        for (JsonNode slot : n.path("image_slots")) {
                            String pid = slot.path("part_id").asText("").trim();
                            List<String> files = new ArrayList<>();
                            if (slot.path("files").isArray()) {
                                for (JsonNode fn : slot.path("files")) {
                                    String f = fn.asText("").trim();
                                    if (!f.isEmpty()) files.add(f);
                                }
                            }
                            if (!pid.isEmpty() && !files.isEmpty()) {
                                slots.put(pid, files);
                            }
                        }
                    }
                    if (!slots.isEmpty()) value = slots;
                }
                default -> {}
            }
        } else if ("Image".equals(def.type()) && status == FillStatus.MISSING) {
            value = Map.of();
        }

        return new FilledItem(value, status, confidence, evidence.isEmpty() ? null : evidence, note);
    }

    private String buildEvidenceBundle(SynthesisContext ctx) {
        StringBuilder sb = new StringBuilder();
        TextExtractionResult text = ctx.textResult();
        sb.append("## BLOCK SCOPES:\n");
        if (text != null && text.blockScopes() != null) {
            for (BlockScopeDecision bs : text.blockScopes()) {
                sb.append("- ").append(bs.blockName()).append(": ").append(bs.scope())
                        .append(" (").append(bs.reason()).append(")\n");
            }
        }

        sb.append("\n## INDEPENDENT PHOTO OBSERVATIONS (").append(ctx.imageResult().observations().size()).append(" photos):\n");
        for (PhotoObservation p : ctx.imageResult().observations()) {
            sb.append("- FILE: ").append(p.filename())
                    .append(" | usable=").append(p.usable())
                    .append(" | distractor=").append(p.distractor());
            if (p.duplicateOf() != null) sb.append(" | duplicateOf=").append(p.duplicateOf());
            sb.append(" | subject=").append(p.subjectCategory())
                    .append(" | candidateSlots=").append(p.candidatePartIds()).append("\n");
            sb.append("  summary: ").append(p.summary()).append("\n");
            if (!p.qualityDefects().isEmpty()) sb.append("  qualityDefects: ").append(p.qualityDefects()).append("\n");
            if (!p.visualFacts().isEmpty()) sb.append("  facts: ").append(p.visualFacts()).append("\n");
            if (!p.ocrReadings().isEmpty()) {
                sb.append("  ocr: ");
                for (OcrReading r : p.ocrReadings()) {
                    sb.append("[").append(r.field()).append("=").append(r.value())
                            .append(" legible=").append(r.legible()).append("] ");
                }
                sb.append("\n");
            }
            if (!p.hazards().isEmpty()) sb.append("  HAZARDS: ").append(p.hazards()).append("\n");
        }

        sb.append("\n## EXTRACTED TEXT CLAIMS (TRANSCRIPT & EXTRA DOCS):\n");
        if (text != null && text.claims() != null) {
            for (TextClaim c : text.claims()) {
                sb.append("- [").append(c.topic()).append("] ").append(c.claim())
                        .append(" | src=").append("extra".equals(c.sourceType()) ? c.file() : "seg#" + c.segment())
                        .append(" | quote=\"").append(c.quote()).append("\"");
                if (c.supersededByLaterStatement()) sb.append(" | SUPERSEDED_LATER");
                if (c.usesAmbiguousTerm()) sb.append(" | AMBIGUOUS_TERM_VERIFY_WITH_PHOTO");
                if (c.undecided()) sb.append(" | UNDECIDED");
                sb.append("\n");
            }
            if (text.mentionedHazards() != null && !text.mentionedHazards().isEmpty()) {
                sb.append("\n## HAZARDS MENTIONED IN TEXT:\n");
                for (String h : text.mentionedHazards()) {
                    sb.append("- ").append(h).append("\n");
                }
            }
            if (text.ambiguousTermsDetected() != null && !text.ambiguousTermsDetected().isEmpty()) {
                sb.append("\n## AMBIGUOUS TERMS IN VISIT:\n");
                text.ambiguousTermsDetected().forEach((k, v) -> sb.append("- ").append(k).append(" -> ").append(v).append("\n"));
            }
        }
        return sb.toString();
    }

    private String buildBlockSpec(int blockIndex, ChecklistBlock block) {
        StringBuilder sb = new StringBuilder();
        if (block.segments() == null) return "";
        for (ChecklistSegment seg : block.segments()) {
            sb.append("### Segment: ").append(seg.name()).append("\n");
            if (seg.items() == null) continue;
            for (ChecklistItem it : seg.items()) {
                if (!it.isFillable()) continue;
                sb.append(describeSingleItem(it)).append("\n");
            }
        }
        return sb.toString();
    }

    private String describeSingleItem(ChecklistItem it) {
        StringBuilder sb = new StringBuilder();
        sb.append("- item_id=").append(it.id())
                .append(" | type=").append(it.type())
                .append(" | title=").append(it.title())
                .append(" | required=").append(it.isRequiredFlag());
        if (it.description() != null && !it.description().isBlank()) {
            sb.append(" | desc=").append(it.description().replace('\n', ' '));
        }
        if ("Radio".equals(it.type()) || "Checkbox".equals(it.type())) {
            sb.append("\n  options: ");
            for (ChecklistPart p : it.safeParts()) {
                sb.append("[").append(p.id()).append(" = \"").append(p.displayLabel()).append("\"] ");
            }
        } else if ("Image".equals(it.type())) {
            sb.append("\n  upload_slots: ");
            for (ChecklistPart p : it.safeParts()) {
                sb.append("[part_id=").append(p.id())
                        .append(", title=\"").append(p.displayLabel()).append("\"")
                        .append(", max=").append(p.maxAttachments() == null ? 50 : p.maxAttachments())
                        .append(", required=").append(p.isRequiredFlag());
                if (p.description() != null && !p.description().isBlank()) {
                    sb.append(", hint=\"").append(p.description().replace('\n', ' ')).append("\"");
                }
                sb.append("] ");
            }
        }
        return sb.toString();
    }

    private Map<String, Object> blockSynthesisSchema() {
        return JsonSchemaBuilder.obj()
                .prop("items", JsonSchemaBuilder.array(singleItemSchema()))
                .prop("flags", JsonSchemaBuilder.array(flagSchema()))
                .build();
    }

    private Map<String, Object> singleItemSchema() {
        Map<String, Object> evidenceSchema = JsonSchemaBuilder.obj()
                .prop("type", JsonSchemaBuilder.strEnum("photo", "transcript"))
                .prop("file", JsonSchemaBuilder.nullableStr())
                .prop("segment", JsonSchemaBuilder.nullableInteger())
                .prop("quote", JsonSchemaBuilder.nullableStr())
                .build();

        Map<String, Object> slotSchema = JsonSchemaBuilder.obj()
                .prop("part_id", JsonSchemaBuilder.str())
                .prop("files", JsonSchemaBuilder.array(JsonSchemaBuilder.str()))
                .build();

        return JsonSchemaBuilder.obj()
                .prop("item_id", JsonSchemaBuilder.str())
                .prop("status", JsonSchemaBuilder.strEnum("filled", "missing", "conflict", "needs_human", "not_applicable"))
                .prop("radio_value", JsonSchemaBuilder.nullableStr())
                .prop("checkbox_values", JsonSchemaBuilder.array(JsonSchemaBuilder.str()))
                .prop("freetext_value", JsonSchemaBuilder.nullableStr())
                .prop("image_slots", JsonSchemaBuilder.array(slotSchema))
                .prop("confidence", JsonSchemaBuilder.number())
                .prop("evidence", JsonSchemaBuilder.array(evidenceSchema))
                .prop("note", JsonSchemaBuilder.nullableStr())
                .build();
    }

    private Map<String, Object> flagSchema() {
        return JsonSchemaBuilder.obj()
                .prop("level", JsonSchemaBuilder.strEnum("high", "medium", "low"))
                .prop("text", JsonSchemaBuilder.str())
                .build();
    }

    private String safeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            return String.valueOf(obj);
        }
    }

    private void emit(SynthesisContext ctx, String stage, String status, int pct, String msg) {
        if (ctx.progressListener() != null) {
            ctx.progressListener().accept(PipelineStageEvent.of(stage, status, pct, msg));
        }
    }

    private record BlockSynthesisOutput(Map<String, FilledItem> items, List<ChecklistFlag> flags) {}
}
