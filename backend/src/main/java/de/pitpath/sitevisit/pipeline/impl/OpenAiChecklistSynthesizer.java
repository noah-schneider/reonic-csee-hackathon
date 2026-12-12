package de.pitpath.sitevisit.pipeline.impl;

import de.pitpath.sitevisit.checklist.ChecklistModels.ChecklistBlock;
import de.pitpath.sitevisit.checklist.ChecklistModels.ChecklistFlag;
import de.pitpath.sitevisit.checklist.ChecklistModels.ChecklistItem;
import de.pitpath.sitevisit.checklist.ChecklistModels.ChecklistSegment;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledChecklist;
import de.pitpath.sitevisit.checklist.ChecklistModels.FilledItem;
import de.pitpath.sitevisit.checklist.Trade;
import de.pitpath.sitevisit.config.PipelineProperties;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.observability.PipelineTracer;
import de.pitpath.sitevisit.observability.TraceContext;
import de.pitpath.sitevisit.pipeline.PipelineModels.PhotoInput;
import de.pitpath.sitevisit.pipeline.PipelineModels.PipelineStageEvent;
import de.pitpath.sitevisit.pipeline.PipelineModels.SynthesisContext;
import de.pitpath.sitevisit.pipeline.VisitEvidence;
import de.pitpath.sitevisit.pipeline.impl.OpenAiBlockWriter.BlockSynthesisOutput;
import de.pitpath.sitevisit.pipeline.spi.ChecklistSynthesizer;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Route statements once, write active blocks in parallel and merge in template order. */
@Component
@RequiredArgsConstructor
public class OpenAiChecklistSynthesizer implements ChecklistSynthesizer {
    private final OpenAiBlockWriter writer;
    private final PipelineProperties pipelineProperties;
    private final OpenAiEvidenceReviewer reviewer;
    private final OpenAiPhotoReviewer photoReviewer;
    private final OpenAiConflictReviewer conflictReviewer;
    private final OpenAiClaimReconciler reconciler;
    private final ProjectScope projectScope;
    private final DecisionRouting decisionRouting;
    private final PipelineTracer tracer;

    @Override
    public String strategyName() {
        return "openai";
    }

    @Override
    public VisitEvidence compareClaims(SynthesisContext context) {
        return reconciler.reconcile(context, context.traceContext());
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
            var excluded = projectScope.excluded(ctx, stageSpan);
            ctx.checkCurrent();
            VisitEvidence evidence = ctx.evidence() == null ? compareClaims(ctx) : ctx.evidence();
            String evidenceBundle = writer.buildEvidenceBundle(ctx, evidence);
            var decisions = decisionRouting.route(ctx.withEvidence(evidence), excluded, stageSpan);
            ctx.audit().routed(decisions);
            var results = writeBlocks(ctx, excluded, decisions, evidenceBundle, stageSpan);
            FilledChecklist checklist = merge(ctx, results);
            tracer.finishSpan(
                    stageSpan,
                    Map.of("itemsFilled", checklist.items().size(), "flags", checklist.flags().size(), "excludedTrades", excluded,
                            "claims", evidence.claims().size(), "comparisons", evidence.comparisons().size()),
                    "DEFAULT", null, Map.of()
            );
            return checklist;
        } catch (CancellationException replaced) {
            tracer.finishSpan(stageSpan, Map.of("status", "superseded"), "WARNING", null, Map.of());
            throw replaced;
        } catch (InterruptedException | ExecutionException | RuntimeException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            tracer.finishSpan(stageSpan, null, "ERROR", e.getMessage(), Map.of());
            throw new IllegalStateException("Checklist synthesis stage failed: " + e.getMessage(), e);
        }
    }

    private List<BlockSynthesisOutput> writeBlocks(SynthesisContext ctx, Set<Trade> excluded,
            Map<String, List<VisitEvidence.Claim>> decisions, String evidenceBundle, TraceContext trace)
            throws InterruptedException, ExecutionException {
        var blocks = ctx.checklist().blocks();
        int limit = pipelineProperties.maxSynthesisConcurrency();
        var completed = new AtomicInteger();
        List<Callable<BlockSynthesisOutput>> jobs = new ArrayList<>();
        for (var block : blocks) {
            int index = jobs.size();
            var trade = Trade.of(block);
            if (trade != null && excluded.contains(trade)) {
                completed.incrementAndGet();
                jobs.add(() -> outOfScope(block));
                continue;
            }
            jobs.add(() -> {
                if (index >= limit) ctx.checkCurrent(); // This block may have waited behind another writer.
                var result = writer.write(index, block, evidenceBundle, decisions, ctx, trace);
                int percent = 58 + (int) Math.round(completed.incrementAndGet() * 27.0 / blocks.size());
                emit(ctx, "synthesis", "running", percent, "Synthesized block: " + block.name());
                return result;
            });
        }
        // Routing may have taken seconds. Don't fan out a draft for obsolete evidence.
        ctx.checkCurrent();
        try (var pool = Executors.newFixedThreadPool(limit, Thread.ofVirtual().factory())) {
            var futures = jobs.stream().map(pool::submit).toList();
            try {
                List<BlockSynthesisOutput> results = new ArrayList<>();
                for (var future : futures) {
                    // Preserve template order. Check the committed queue while a writer is in flight.
                    while (true) {
                        try {
                            results.add(future.get(1, TimeUnit.SECONDS));
                            break;
                        } catch (TimeoutException waiting) {
                            ctx.checkCurrent();
                        } catch (ExecutionException failed) {
                            // A worker can detect a replacement before the coordinating thread does.
                            if (failed.getCause() instanceof CancellationException stopped) throw stopped;
                            throw failed;
                        }
                    }
                }
                return results;
            } finally {
                // Interrupt any outstanding calls and join their cleanup before closing the trace.
                pool.shutdownNow();
            }
        }
    }

    private FilledChecklist merge(SynthesisContext ctx, List<BlockSynthesisOutput> blocks) {
        Map<String, FilledItem> items = new LinkedHashMap<>();
        List<ChecklistFlag> flags = new ArrayList<>();
        for (var block : blocks) {
            items.putAll(block.items());
            for (String id : block.incomplete()) {
                ctx.audit().incompleteItem(id, block.items().containsKey(id));
                items.putIfAbsent(id, new FilledItem(null, FillStatus.NEEDS_HUMAN, null, List.of(),
                        "No unique answer was returned for this question. Check the visit evidence."));
            }
            flags.addAll(block.flags());
        }
        return new FilledChecklist(items, deduplicateFlags(flags));
    }

    private BlockSynthesisOutput outOfScope(ChecklistBlock block) {
        Map<String, FilledItem> items = new LinkedHashMap<>();
        var skipped = new FilledItem(null, FillStatus.NOT_APPLICABLE, null, List.of(),
                "Outside the work requested for this visit.");
        if (block.segments() != null) {
            for (ChecklistSegment segment : block.segments()) {
                if (segment.items() == null) continue;
                for (ChecklistItem item : segment.items()) {
                    if (item.isFillable()) items.put(item.id(), skipped);
                }
            }
        }
        return new BlockSynthesisOutput(items, List.of());
    }

    @Override
    public FilledItem repairItem(ChecklistItem item, FilledItem invalidItem, List<String> validationErrors,
                                 SynthesisContext ctx, TraceContext traceContext) {
        return writer.repairItem(item, invalidItem, validationErrors, ctx, traceContext);
    }

    @Override
    public Optional<FilledChecklist> reviewConflicts(FilledChecklist draft, SynthesisContext context, TraceContext trace) {
        return Optional.of(conflictReviewer.reconcile(draft, context, trace));
    }

    @Override
    public Map<String, FilledItem> reviewPhotos(FilledChecklist proposed, SynthesisContext context,
                                                List<PhotoInput> photos, TraceContext trace) {
        if (!"staged-openai".equals(pipelineProperties.imageStrategy())) return Map.of();
        return photoReviewer.review(proposed, context, photos, trace);
    }

    @Override
    public Optional<EvidenceReview> review(FilledChecklist candidate, Map<String, FilledItem> originals,
                                           SynthesisContext context, TraceContext trace) {
        return Optional.of(reviewer.review(candidate, originals, context, trace));
    }

    // Sort before deduplication so the strongest warning survives. Preserve punctuation in readings.
    static List<ChecklistFlag> deduplicateFlags(List<ChecklistFlag> rawFlags) {
        Map<String, ChecklistFlag> unique = new LinkedHashMap<>();
        for (ChecklistFlag flag : sortFlags(rawFlags)) {
            String key = flag.text().strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
            unique.putIfAbsent(key, flag);
        }
        return List.copyOf(unique.values());
    }

    private static List<ChecklistFlag> sortFlags(List<ChecklistFlag> flags) {
        return flags.stream().sorted(Comparator.comparingInt(ChecklistFlag::severityOrder)).toList();
    }

    private void emit(SynthesisContext ctx, String stage, String status, int pct, String msg) {
        if (ctx.progressListener() != null) {
            ctx.progressListener().accept(PipelineStageEvent.of(stage, status, pct, msg));
        }
    }
}
