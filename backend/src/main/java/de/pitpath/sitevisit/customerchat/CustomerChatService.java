package de.pitpath.sitevisit.customerchat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.checklist.ChecklistEngine;
import de.pitpath.sitevisit.checklist.ChecklistModels.IndexedItem;
import de.pitpath.sitevisit.customerchat.CustomerChatApi.*;
import de.pitpath.sitevisit.customerchat.CustomerMessageEntity.Direction;
import de.pitpath.sitevisit.customerchat.CustomerMessageEntity.Kind;
import de.pitpath.sitevisit.customerchat.agent.CustomerChatAgent.*;
import de.pitpath.sitevisit.customerchat.agent.RuleBasedCustomerChatAgent;
import de.pitpath.sitevisit.customerchat.channel.WhatsAppChannel;
import de.pitpath.sitevisit.customerchat.funding.*;
import de.pitpath.sitevisit.entities.VisitEntity;
import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.exceptions.types.ConflictException;
import de.pitpath.sitevisit.exceptions.types.ResourceNotFoundException;
import de.pitpath.sitevisit.responses.VisitChecklistResponse;
import de.pitpath.sitevisit.responses.VisitPhotoResponse;
import de.pitpath.sitevisit.services.VisitChecklistService;
import de.pitpath.sitevisit.services.VisitPhotoService;
import de.pitpath.sitevisit.services.VisitService;
import de.pitpath.sitevisit.services.VisitSourceService;
import de.pitpath.sitevisit.services.WhatsAppQuestions;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The customer WhatsApp survey. A consultant selects open points (and optionally the funding
 * check), approves the first message, and from then on the agent replies on its own: it asks
 * back only for what is missing or unclear, at most {@link #MAX_FOLLOW_UP_ROUNDS} times.
 *
 * <p>Answers become a visit source and the normal pipeline updates the checklist. Funding
 * replies are parsed on arrival and only the structured result is stored, in its own table.
 * Nothing here logs message content.
 */
@Service
public class CustomerChatService {
    private static final Logger log = LoggerFactory.getLogger(CustomerChatService.class);
    public static final int MAX_TOPICS = 5;
    public static final int MAX_FOLLOW_UP_ROUNDS = 2;
    private static final List<ConversationStatus> RUNNING = List.of(ConversationStatus.ACTIVE, ConversationStatus.FUNDING);
    private static final DateTimeFormatter SOURCE_DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private final CustomerConversationRepository conversations;
    private final CustomerMessageRepository messages;
    private final CustomerFundingAnswersRepository fundingAnswers;
    private final VisitService visits;
    private final VisitChecklistService checklists;
    private final VisitSourceService sources;
    private final VisitPhotoService photos;
    private final ChecklistEngine engine;
    private final WhatsAppChannel channel;
    private final CustomerChatAgents agents;
    private final FundingCalculator calculator;
    private final CustomerChatProperties properties;
    private final ObjectMapper json;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final Map<UUID, Object> locks = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "customer-chat");
        t.setDaemon(true);
        return t;
    });

    public CustomerChatService(CustomerConversationRepository conversations, CustomerMessageRepository messages,
                               CustomerFundingAnswersRepository fundingAnswers, VisitService visits,
                               VisitChecklistService checklists, VisitSourceService sources,
                               VisitPhotoService photos, ChecklistEngine engine,
                               WhatsAppChannel channel, CustomerChatAgents agents, FundingCalculator calculator,
                               CustomerChatProperties properties, ObjectMapper json, Clock clock, TransactionTemplate tx) {
        this.conversations = conversations;
        this.messages = messages;
        this.fundingAnswers = fundingAnswers;
        this.visits = visits;
        this.checklists = checklists;
        this.sources = sources;
        this.photos = photos;
        this.engine = engine;
        this.channel = channel;
        this.agents = agents;
        this.calculator = calculator;
        this.properties = properties;
        this.json = json;
        this.clock = clock;
        this.tx = tx;
    }

    @PreDestroy
    void stop() {
        scheduler.shutdownNow();
    }

    // ------------------------------------------------------------------ consultant API

    public View draft(UUID visitId, DraftRequest request) {
        VisitEntity visit = visits.get(visitId);
        VisitChecklistResponse checklist = checklists.checklist(visitId);
        List<String> ids = request.topics() == null ? List.of() : request.topics().stream().distinct().toList();
        if (ids.size() > MAX_TOPICS) throw new BadRequestException("Select up to five open points");
        if (ids.isEmpty() && !request.includeFunding()) {
            throw new BadRequestException("Select at least one open point or the funding check");
        }
        Map<String, WhatsAppQuestions.Question> available = new LinkedHashMap<>();
        checklist.followUpQuestions().forEach(q -> available.put(q.id(), q));
        Map<String, IndexedItem> items = engine.indexById(checklist.checklist());
        boolean de = !"en".equals(request.language());
        List<TopicState> topics = new ArrayList<>();
        for (String id : ids) {
            WhatsAppQuestions.Question question = available.get(id);
            if (question == null) {
                throw new ConflictException("The selected open points have changed. Check your selection and try again.");
            }
            IndexedItem item = items.get(id);
            boolean photo = item != null && "Image".equals(item.item().type());
            topics.add(new TopicState(id, question.label(), question.text(de), photo, TopicState.Status.ASKED,
                    null, null, List.of(), null));
        }
        String scope = visit.getDetails() == null ? null : visit.getDetails().scope();
        String fundingMode = !request.includeFunding() ? "NONE" : "pv".equals(scope) ? "PV_ONLY" : "HEAT_PUMP";
        return inTx(() -> {
            if (!conversations.findByVisitIdAndStatusIn(visitId, RUNNING).isEmpty()) {
                throw new ConflictException("A customer chat is already running for this visit. Close it before starting another.");
            }
            conversations.findByVisitIdAndStatusIn(visitId, List.of(ConversationStatus.DRAFT)).forEach(old -> {
                old.setStatus(ConversationStatus.CLOSED);
                conversations.save(old);
            });
            var conversation = new CustomerConversationEntity();
            conversation.setVisitId(visitId);
            conversation.setStatus(ConversationStatus.DRAFT);
            conversation.setLanguage(de ? "de" : "en");
            conversation.setChannel(channel.name());
            conversation.setCustomerPhone(request.phone() == null ? null : request.phone().replaceAll("[^0-9+]", ""));
            conversation.setIncludeFunding(request.includeFunding());
            conversation.setFundingMode(fundingMode);
            conversation.setFundingStatus(request.includeFunding() ? FundingStatus.WAITING : FundingStatus.NOT_REQUESTED);
            conversation.setPlannedCostEur(request.plannedHeatPumpCostEur());
            conversation.setTopicsJson(write(topics));
            conversation.setDraftMessage(MessageComposer.first(visit.getCustomerName(), topics, fundingMode, de));
            return view(conversations.save(conversation));
        });
    }

    public View approve(UUID visitId, UUID conversationId, ApproveRequest request) {
        synchronized (lock(conversationId)) {
            return inTx(() -> {
                CustomerConversationEntity c = find(visitId, conversationId);
                if (c.getStatus() != ConversationStatus.DRAFT) throw new ConflictException("This message was already approved");
                if (!channel.simulated() && (c.getCustomerPhone() == null || c.getCustomerPhone().isBlank())) {
                    throw new BadRequestException("Add the customer's mobile number before sending");
                }
                String text = request != null && request.message() != null && !request.message().isBlank()
                        ? request.message().strip() : c.getDraftMessage();
                c.setDraftMessage(null);
                c.setApprovedAt(Instant.now(clock));
                List<TopicState> topics = topics(c);
                send(c, text, Kind.QUESTIONS, false);
                if (topics.isEmpty()) {
                    if ("HEAT_PUMP".equals(c.getFundingMode())) {
                        startFunding(c);
                    } else {
                        send(c, FundingQuestions.pvNote(c.german()), Kind.FUNDING, true);
                        c.setFundingStatus(FundingStatus.PV_ONLY);
                        complete(c);
                    }
                } else {
                    c.setStatus(ConversationStatus.ACTIVE);
                }
                return view(conversations.save(c));
            });
        }
    }

    /** Discards a draft, or stops a running chat and hands over what the customer has sent so far. */
    public View close(UUID visitId, UUID conversationId) {
        synchronized (lock(conversationId)) {
            return inTx(() -> {
                CustomerConversationEntity c = find(visitId, conversationId);
                switch (c.getStatus()) {
                    case DRAFT -> c.setStatus(ConversationStatus.CLOSED);
                    case ACTIVE -> {
                        finishTopics(c);
                        if (c.isIncludeFunding()) c.setFundingStatus(FundingStatus.INCOMPLETE);
                        c.setStatus(ConversationStatus.CLOSED);
                        c.setCompletedAt(Instant.now(clock));
                    }
                    case FUNDING -> {
                        c.setFundingStatus(FundingStatus.INCOMPLETE);
                        c.setFundingStep(null);
                        c.setStatus(ConversationStatus.CLOSED);
                        c.setCompletedAt(Instant.now(clock));
                    }
                    default -> { }
                }
                return view(conversations.save(c));
            });
        }
    }

    public Optional<View> latest(UUID visitId) {
        visits.get(visitId);
        return conversations.findFirstByVisitIdOrderByCreatedAtDesc(visitId).map(this::view);
    }

    public View get(UUID visitId, UUID conversationId) {
        return view(find(visitId, conversationId));
    }

    // ------------------------------------------------------------------ inbound (demo page / webhook)

    public record IncomingPhoto(String filename, String contentType, byte[] bytes) {}

    /** Accepts a customer message. Returns the stored message id. */
    public UUID receive(UUID conversationId, String text, List<IncomingPhoto> photos, String externalId) {
        String body = text == null || text.isBlank() ? null : text.strip();
        List<IncomingPhoto> files = photos == null ? List.of() : photos;
        if (body == null && files.isEmpty()) throw new BadRequestException("Send a text or a photo");
        if (body != null && body.length() > 4000) throw new BadRequestException("Message is too long");
        UUID id;
        boolean schedule;
        synchronized (lock(conversationId)) {
            CustomerConversationEntity c = conversations.findById(conversationId)
                    .orElseThrow(() -> new ResourceNotFoundException("Conversation not found"));
            if (c.getStatus() == ConversationStatus.DRAFT) throw new ConflictException("The chat has not been sent yet");
            if (externalId != null && messages.existsByConversationIdAndExternalId(conversationId, externalId)) return null;
            List<PhotoInfo> stored = storePhotos(c, files);
            if (c.getStatus() == ConversationStatus.FUNDING && body != null) {
                // Funding replies are parsed now and never stored as text.
                id = inTx(() -> handleFunding(c, body, stored, externalId));
                return id;
            }
            boolean active = c.getStatus() == ConversationStatus.ACTIVE;
            id = inTx(() -> {
                var m = new CustomerMessageEntity();
                m.setConversationId(conversationId);
                m.setDirection(Direction.INBOUND);
                m.setKind(Kind.REPLY);
                m.setBody(body);
                m.setPhotoFilenames(stored.isEmpty() ? null : write(stored));
                m.setProcessed(!active);
                m.setExternalId(externalId);
                return messages.save(m).getId();
            });
            schedule = active;
        }
        if (schedule) {
            if (properties.replyDelaySeconds() <= 0) processPending(conversationId);
            else scheduler.schedule(() -> safely(conversationId), properties.replyDelaySeconds(), TimeUnit.SECONDS);
        }
        return id;
    }

    private void safely(UUID conversationId) {
        try {
            processPending(conversationId);
        } catch (RuntimeException e) {
            log.warn("Customer chat {} could not process replies: {}", conversationId, e.getClass().getSimpleName());
        }
    }

    /** Lets the agent answer the unprocessed customer messages, once they have stopped arriving. */
    public void processPending(UUID conversationId) {
        synchronized (lock(conversationId)) {
            CustomerConversationEntity c = conversations.findById(conversationId).orElse(null);
            if (c == null || c.getStatus() != ConversationStatus.ACTIVE) return;
            List<CustomerMessageEntity> pending = messages.findByConversationIdOrderByCreatedAtAsc(conversationId).stream()
                    .filter(m -> m.getDirection() == Direction.INBOUND && !m.isProcessed()).toList();
            if (pending.isEmpty()) return;
            Duration delay = Duration.ofSeconds(Math.max(0, properties.replyDelaySeconds()));
            Instant newest = pending.getLast().getCreatedAt();
            Instant due = newest.plus(delay).minusMillis(250);
            if (Instant.now().isBefore(due)) {
                scheduler.schedule(() -> safely(conversationId), Duration.between(Instant.now(), due).toMillis() + 300,
                        TimeUnit.MILLISECONDS);
                return;
            }
            List<TopicState> topics = topics(c);
            List<InboundPiece> pieces = pending.stream().map(m -> new InboundPiece(m.getBody(), photos(m))).toList();
            AgentTurn turn = agents.interpret(new AgentInput(c.german(), topics, pieces, c.getFollowUpRounds(), MAX_FOLLOW_UP_ROUNDS));
            List<TopicState> updated = apply(topics, turn, pieces);
            inTx(() -> {
                pending.forEach(m -> {
                    m.setProcessed(true);
                    messages.save(m);
                });
                c.setTopicsJson(write(updated));
                advance(c, updated, turn);
                conversations.save(c);
                return null;
            });
        }
    }

    // ------------------------------------------------------------------ topic phase

    /** Validates the agent's updates: known open topics, verbatim quotes, real photos, usable photos. */
    static List<TopicState> apply(List<TopicState> topics, AgentTurn turn, List<InboundPiece> pieces) {
        Map<String, PhotoInfo> photos = new HashMap<>();
        pieces.forEach(p -> p.photos().forEach(ph -> photos.put(ph.filename(), ph)));
        List<String> texts = pieces.stream().map(InboundPiece::text).filter(Objects::nonNull).toList();
        List<TopicState> out = new ArrayList<>(topics);
        for (TopicUpdate u : turn.updates()) {
            int index = indexOf(out, u.topicId());
            if (index < 0 || !out.get(index).open()) continue;
            TopicState topic = out.get(index);
            List<String> files = u.photos().stream().filter(photos::containsKey).distinct().toList();
            String quote = u.quote() != null && texts.stream().anyMatch(t -> t.contains(u.quote())) ? u.quote() : null;
            if (quote == null && u.answer() != null) {
                // The quote must be verbatim. Fall back to the message that contains the answer, or the only message.
                quote = texts.stream().filter(t -> t.contains(u.answer())).findFirst()
                        .orElse(texts.size() == 1 ? texts.getFirst() : null);
            }
            boolean badPhotos = !files.isEmpty() && files.stream().allMatch(f -> photos.get(f).unusable());
            if ("answered".equals(u.status()) && !badPhotos && (quote != null || !files.isEmpty())) {
                List<String> usable = files.stream().filter(f -> !photos.get(f).unusable()).toList();
                out.set(index, topic.answered(u.answer() == null ? "Photo sent" : u.answer(), quote, usable));
            } else if ("answered".equals(u.status()) || "unclear".equals(u.status())) {
                String reason = u.reason();
                if (badPhotos && (reason == null || !reason.startsWith("Photo too"))) {
                    reason = files.stream().anyMatch(f -> photos.get(f).dark()) ? "Photo too dark to read" : "Photo too blurry to read";
                }
                if (reason == null) reason = quote == null ? "Answer could not be matched to the customer's words" : "Answer unclear";
                out.set(index, topic.unclear(u.answer(), quote, files, reason));
            }
        }
        return out;
    }

    private void advance(CustomerConversationEntity c, List<TopicState> topics, AgentTurn turn) {
        boolean de = c.german();
        List<TopicState> open = topics.stream().filter(TopicState::open).toList();
        if (open.isEmpty() || c.getFollowUpRounds() >= MAX_FOLLOW_UP_ROUNDS) {
            finishTopics(c);
            boolean complete = topics(c).stream().allMatch(t -> t.status() == TopicState.Status.ANSWERED);
            if ("HEAT_PUMP".equals(c.getFundingMode())) {
                send(c, MessageComposer.thanks(de, complete, true), Kind.THANKS, false);
                startFunding(c);
            } else if ("PV_ONLY".equals(c.getFundingMode())) {
                send(c, MessageComposer.thanks(de, complete, false), Kind.THANKS, false);
                send(c, FundingQuestions.pvNote(de), Kind.FUNDING, true);
                c.setFundingStatus(FundingStatus.PV_ONLY);
                complete(c);
            } else {
                send(c, MessageComposer.thanks(de, complete, false), Kind.THANKS, false);
                complete(c);
            }
            return;
        }
        // Each open topic gets exactly one question: the agent's if it passes the guard, else our own wording.
        Map<String, String> proposed = new HashMap<>();
        for (Ask ask : turn.asks()) {
            if (ask.topicId() != null && MessageComposer.safeQuestion(ask.question())) {
                proposed.putIfAbsent(ask.topicId(), ask.question().strip());
            }
        }
        List<String> asks = open.stream()
                .map(t -> proposed.getOrDefault(t.id(), RuleBasedCustomerChatAgent.askFor(t, t.reason(), de)))
                .toList();
        c.setFollowUpRounds(c.getFollowUpRounds() + 1);
        send(c, MessageComposer.followUp(asks, de, c.getFollowUpRounds() == MAX_FOLLOW_UP_ROUNDS), Kind.FOLLOW_UP, false);
    }

    /** Marks unanswered topics and hands the answers to the visit as a quoted source. */
    private void finishTopics(CustomerConversationEntity c) {
        List<TopicState> finished = topics(c).stream().map(TopicState::finished).toList();
        c.setTopicsJson(write(finished));
        List<CustomerMessageEntity> replies = messages.findByConversationIdOrderByCreatedAtAsc(c.getId()).stream()
                .filter(m -> m.getDirection() == Direction.INBOUND && !m.isFunding()).toList();
        if (replies.isEmpty() || c.getSourceFilename() != null) return;
        LocalDate today = LocalDate.now(clock);
        String title = "Customer WhatsApp answers, " + SOURCE_DATE.format(today);
        String text = sourceText(title, finished, replies, c.german());
        String filename = title + ".txt";
        var existing = sources.listSources(c.getVisitId()).stream().map(s -> s.filename()).toList();
        for (int n = 2; existing.contains("extra/" + filename); n++) filename = title + " (" + n + ").txt";
        sources.uploadDocument(c.getVisitId(), filename, text, null, true);
        c.setSourceFilename("extra/" + filename);
    }

    private String sourceText(String title, List<TopicState> topics, List<CustomerMessageEntity> replies, boolean de) {
        StringBuilder out = new StringBuilder(title).append('\n');
        out.append("Answers the customer sent by WhatsApp after the site visit. Reported by the customer, not checked on site.\n");
        for (TopicState t : topics) {
            out.append("\n").append(t.label()).append("\n");
            out.append("Question: ").append(t.question()).append("\n");
            if (t.quote() != null) out.append("Customer: \"").append(t.quote()).append("\"\n");
            if (!t.photos().isEmpty()) out.append("Customer photos: ").append(String.join(", ", t.photos())).append("\n");
            out.append("Status: ").append(switch (t.status()) {
                case ANSWERED -> "answered by the customer";
                case NEEDS_REVIEW -> "needs review. " + (t.reason() == null ? "Answer unclear" : t.reason());
                case MISSING -> "no answer from the customer";
                default -> t.status().name().toLowerCase(Locale.ROOT);
            }).append("\n");
        }
        out.append("\nCustomer messages, verbatim:\n");
        for (CustomerMessageEntity m : replies) {
            List<PhotoInfo> photos = photos(m);
            out.append("- ");
            if (m.getBody() != null) out.append(m.getBody().replace("\n", " / "));
            if (!photos.isEmpty()) {
                if (m.getBody() != null) out.append(' ');
                out.append("[photos: ").append(String.join(", ", photos.stream().map(PhotoInfo::filename).toList())).append(']');
            }
            out.append('\n');
        }
        return out.toString();
    }

    // ------------------------------------------------------------------ funding phase

    private void startFunding(CustomerConversationEntity c) {
        FundingAnswers empty = FundingAnswers.empty();
        FundingQuestions.Step step = FundingQuestions.next(empty, calculator.rules()).orElseThrow();
        c.setStatus(ConversationStatus.FUNDING);
        c.setFundingStatus(FundingStatus.IN_PROGRESS);
        c.setFundingStep(step.name());
        c.setFundingRetries(0);
        send(c, FundingQuestions.intro(c.german()) + "\n\n" + FundingQuestions.question(step, c.german()), Kind.FUNDING, true);
    }

    private UUID handleFunding(CustomerConversationEntity c, String text, List<PhotoInfo> photos, String externalId) {
        var m = new CustomerMessageEntity();
        m.setConversationId(c.getId());
        m.setDirection(Direction.INBOUND);
        m.setKind(Kind.REPLY);
        m.setFunding(true);
        m.setBody(null);
        m.setPhotoFilenames(photos.isEmpty() ? null : write(photos));
        m.setProcessed(true);
        m.setExternalId(externalId);
        UUID id = messages.save(m).getId();
        boolean de = c.german();
        if (FundingQuestions.isStop(text)) {
            c.setFundingStatus(FundingStatus.DECLINED);
            c.setFundingStep(null);
            send(c, MessageComposer.fundingDeclined(de), Kind.THANKS, false);
            complete(c);
            conversations.save(c);
            return id;
        }
        CustomerFundingAnswersEntity stored = fundingAnswers.findByConversationId(c.getId()).orElseGet(() -> {
            var e = new CustomerFundingAnswersEntity();
            e.setConversationId(c.getId());
            e.setVisitId(c.getVisitId());
            return e;
        });
        FundingQuestions.Step step = FundingQuestions.Step.valueOf(c.getFundingStep());
        LocalDate today = LocalDate.now(clock);
        Optional<FundingAnswers> parsed = FundingQuestions.apply(step, text, stored.answers(), today);
        if (parsed.isEmpty()) {
            if (c.getFundingRetries() < 1) {
                c.setFundingRetries(c.getFundingRetries() + 1);
                send(c, FundingQuestions.retry(de) + "\n\n" + FundingQuestions.question(step, de), Kind.FUNDING, true);
                conversations.save(c);
                return id;
            }
            parsed = unknown(step, stored.answers());
            if (parsed.isEmpty()) {
                c.setFundingStatus(FundingStatus.INCOMPLETE);
                c.setFundingStep(null);
                send(c, MessageComposer.fundingIncomplete(de), Kind.THANKS, false);
                complete(c);
                conversations.save(c);
                return id;
            }
        }
        c.setFundingRetries(0);
        stored.answers(parsed.get());
        Optional<FundingQuestions.Step> next = FundingQuestions.next(parsed.get(), calculator.rules());
        if (next.isPresent()) {
            fundingAnswers.save(stored);
            c.setFundingStep(next.get().name());
            send(c, FundingQuestions.question(next.get(), de), Kind.FUNDING, true);
            conversations.save(c);
            return id;
        }
        FundingEstimate estimate = calculator.estimate(parsed.get(), today, c.getPlannedCostEur());
        stored.setEstimatePercent(estimate.percent());
        stored.setEstimateAmountEur(estimate.amountEur());
        stored.setEligibleCostEur(estimate.eligibleCostEur());
        stored.setCostAssumed(estimate.costAssumed());
        stored.setRulesAsOf(calculator.rules().asOf().toString());
        fundingAnswers.save(stored);
        c.setFundingStep(null);
        c.setFundingTotalEur(estimate.eligible() ? estimate.amountEur() : 0);
        c.setFundingStatus(estimate.eligible() ? FundingStatus.COMPLETED : FundingStatus.NOT_ELIGIBLE);
        boolean alsoPv = false;
        VisitEntity visit = visits.get(c.getVisitId());
        if (visit.getDetails() != null && "both".equals(visit.getDetails().scope())) alsoPv = true;
        send(c, FundingQuestions.estimateMessage(estimate, de, alsoPv), Kind.FUNDING, true);
        send(c, MessageComposer.fundingThanks(de), Kind.THANKS, false);
        complete(c);
        conversations.save(c);
        return id;
    }

    /** After a second unreadable reply, record "unknown" where the estimate can do without it. */
    private static Optional<FundingAnswers> unknown(FundingQuestions.Step step, FundingAnswers a) {
        return switch (step) {
            case OCCUPANCY, UNITS -> Optional.empty();
            case PERMIT -> Optional.of(a.withPermit(Answer.UNKNOWN));
            case HEATING_TYPE -> Optional.of(a.withHeatingType(HeatingType.OTHER));
            case HEATING_AGE -> Optional.of(a.withHeatingAge(FundingAnswers.UNKNOWN_AGE));
            case HEATING_WORKING -> Optional.of(a.withHeatingWorking(Answer.UNKNOWN));
            case INCOME -> Optional.of(a.withIncome(IncomeBand.NOT_DISCLOSED));
            case CHILD -> Optional.of(a.withChild(Answer.UNKNOWN));
        };
    }

    // ------------------------------------------------------------------ helpers

    private void complete(CustomerConversationEntity c) {
        c.setStatus(ConversationStatus.COMPLETED);
        c.setCompletedAt(Instant.now(clock));
    }

    private void send(CustomerConversationEntity c, String text, Kind kind, boolean funding) {
        var m = new CustomerMessageEntity();
        m.setConversationId(c.getId());
        m.setDirection(Direction.OUTBOUND);
        m.setKind(kind);
        m.setBody(text);
        m.setFunding(funding);
        m.setProcessed(true);
        try {
            m.setExternalId(channel.send(c.getCustomerPhone(), text));
        } catch (RuntimeException e) {
            log.warn("WhatsApp delivery failed for conversation {}: {}", c.getId(), e.getClass().getSimpleName());
            m.setDelivery("FAILED");
        }
        messages.save(m);
        // Keep message order stable even within the same millisecond.
        messages.flush();
    }

    private List<PhotoInfo> storePhotos(CustomerConversationEntity c, List<IncomingPhoto> files) {
        if (files.isEmpty()) return List.of();
        long existing = messages.findByConversationIdOrderByCreatedAtAsc(c.getId()).stream()
                .mapToLong(m -> photos(m).size()).sum();
        String prefix = "whatsapp-" + LocalDate.now(clock) + "-" + c.getId().toString().substring(0, 4) + "-";
        List<PhotoInfo> out = new ArrayList<>();
        for (IncomingPhoto file : files) {
            String type = file.contentType() == null ? "image/jpeg" : file.contentType();
            String extension = type.contains("png") ? ".png" : type.contains("webp") ? ".webp" : ".jpg";
            String name = prefix + (existing + out.size() + 1) + extension;
            VisitPhotoResponse photo = photos.uploadPhoto(c.getVisitId(), name, type, file.bytes(), false);
            boolean dark = photo.quality() != null && photo.quality().likelyDark();
            boolean blurry = photo.quality() != null && photo.quality().likelyBlurry();
            out.add(new PhotoInfo(photo.filename(), dark, blurry));
        }
        return out;
    }

    private List<PhotoInfo> photos(CustomerMessageEntity m) {
        if (m.getPhotoFilenames() == null) return List.of();
        try {
            return json.readValue(m.getPhotoFilenames(), new TypeReference<List<PhotoInfo>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    List<TopicState> topics(CustomerConversationEntity c) {
        try {
            return json.readValue(c.getTopicsJson(), new TypeReference<List<TopicState>>() {});
        } catch (Exception e) {
            throw new IllegalStateException("Unreadable conversation topics", e);
        }
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static int indexOf(List<TopicState> topics, String id) {
        for (int i = 0; i < topics.size(); i++) if (topics.get(i).id().equals(id)) return i;
        return -1;
    }

    private CustomerConversationEntity find(UUID visitId, UUID conversationId) {
        return conversations.findByIdAndVisitId(conversationId, visitId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer chat not found"));
    }

    private Object lock(UUID id) {
        return locks.computeIfAbsent(id, k -> new Object());
    }

    private <T> T inTx(java.util.function.Supplier<T> work) {
        return tx.execute(status -> work.get());
    }

    // ------------------------------------------------------------------ demo page (simulated customer phone)

    public record PhoneMessage(UUID id, String direction, String text, boolean fundingReply, List<String> photoUrls, Instant at) {}

    public record PhoneView(String customerName, String status, boolean typing, String language, List<PhoneMessage> messages) {}

    /**
     * What the customer's phone shows. Includes the funding questions and estimate (they are the
     * customer's own), but not their funding replies, which were never stored.
     */
    public PhoneView phone(UUID conversationId) {
        CustomerConversationEntity c = conversations.findById(conversationId)
                .orElseThrow(() -> new ResourceNotFoundException("Conversation not found"));
        if (c.getStatus() == ConversationStatus.DRAFT) throw new ResourceNotFoundException("Conversation not sent yet");
        Map<String, String> urls = new HashMap<>();
        photos.listPhotos(c.getVisitId()).forEach(p -> urls.put(p.filename(),
                p.thumbnailUrl() != null ? p.thumbnailUrl() : p.originalUrl()));
        List<CustomerMessageEntity> all = messages.findByConversationIdOrderByCreatedAtAsc(conversationId);
        List<PhoneMessage> out = all.stream().map(m -> new PhoneMessage(m.getId(),
                m.getDirection() == Direction.OUTBOUND ? "outbound" : "inbound", m.getBody(),
                m.getDirection() == Direction.INBOUND && m.isFunding(),
                photos(m).stream().map(p -> urls.get(p.filename())).filter(Objects::nonNull).toList(),
                m.getCreatedAt())).toList();
        boolean typing = all.stream().anyMatch(m -> m.getDirection() == Direction.INBOUND && !m.isProcessed());
        VisitEntity visit = visits.get(c.getVisitId());
        return new PhoneView(visit.getCustomerName(), c.getStatus().name().toLowerCase(Locale.ROOT), typing,
                c.getLanguage(), out);
    }

    // ------------------------------------------------------------------ views

    /** The consultant's view. Funding messages collapse into one redacted line; answers never appear. */
    View view(CustomerConversationEntity c) {
        List<MessageView> out = new ArrayList<>();
        boolean inFunding = false;
        List<CustomerMessageEntity> all = c.getId() == null ? List.of() : messages.findByConversationIdOrderByCreatedAtAsc(c.getId());
        for (CustomerMessageEntity m : all) {
            List<String> files = photos(m).stream().map(PhotoInfo::filename).toList();
            if (m.isFunding()) {
                if (!inFunding) out.add(new MessageView(m.getId(), "system", fundingRedaction(c), true, null, m.getCreatedAt()));
                inFunding = true;
                // Photos are visit evidence even if they arrive during the funding block.
                if (!files.isEmpty()) out.add(new MessageView(m.getId(), "inbound", null, false, files, m.getCreatedAt()));
                continue;
            }
            inFunding = false;
            out.add(new MessageView(m.getId(), m.getDirection() == Direction.OUTBOUND ? "outbound" : "inbound",
                    m.getBody(), false, files.isEmpty() ? null : files, m.getCreatedAt()));
        }
        boolean awaiting = all.stream().anyMatch(m -> m.getDirection() == Direction.INBOUND && !m.isProcessed());
        List<TopicView> topics = topics(c).stream().map(t -> new TopicView(t.id(), t.label(),
                switch (t.status()) {
                    case ASKED -> "waiting";
                    case UNCLEAR -> "asked_again";
                    case ANSWERED -> "answered";
                    case MISSING -> "missing";
                    case NEEDS_REVIEW -> "needs_review";
                }, t.answer(), t.reason(), t.photos().isEmpty() ? null : t.photos())).toList();
        return new View(c.getId(), c.getVisitId(), c.getStatus().name().toLowerCase(Locale.ROOT), c.getLanguage(),
                c.getChannel(), channel.simulated(), agents.active().name(),
                "After you approve the first message, the assistant replies on its own: it only asks again about these "
                        + "points, at most twice, then thanks the customer.",
                c.getDraftMessage(), topics, c.getFollowUpRounds(), MAX_FOLLOW_UP_ROUNDS, fundingView(c), out, awaiting,
                c.getSourceFilename(), properties.demoEnabled() ? "/demo/whatsapp/" + c.getId() : null,
                c.getCreatedAt(), c.getApprovedAt(), c.getCompletedAt());
    }

    private static String fundingRedaction(CustomerConversationEntity c) {
        return switch (c.getFundingStatus()) {
            case IN_PROGRESS -> "Funding check in progress · answers hidden";
            case PV_ONLY -> "Funding note sent";
            case DECLINED -> "Funding check declined";
            default -> "Funding check answered · answers hidden";
        };
    }

    private static FundingView fundingView(CustomerConversationEntity c) {
        if (!c.isIncludeFunding()) return new FundingView(false, "not_requested", null, null);
        String status = c.getFundingStatus().name().toLowerCase(Locale.ROOT);
        String line = switch (c.getFundingStatus()) {
            case WAITING -> "Funding check follows the open points";
            case IN_PROGRESS -> "Funding check in progress";
            case COMPLETED -> "Funding check completed · approx. " + FundingQuestions.euro(c.getFundingTotalEur(), false);
            case NOT_ELIGIBLE -> "Funding check completed · no KfW grant expected";
            case DECLINED -> "Funding check declined by the customer";
            case PV_ONLY -> "PV only · customer told there is no federal grant";
            case INCOMPLETE -> "Funding check not finished";
            case NOT_REQUESTED -> null;
        };
        Integer total = c.getFundingStatus() == FundingStatus.COMPLETED ? c.getFundingTotalEur() : null;
        return new FundingView(true, status, line, total);
    }
}
