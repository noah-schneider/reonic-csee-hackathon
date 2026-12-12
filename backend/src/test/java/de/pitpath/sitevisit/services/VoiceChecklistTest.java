package de.pitpath.sitevisit.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.enums.Attendance;
import de.pitpath.sitevisit.enums.FillStatus;
import de.pitpath.sitevisit.requests.*;
import de.pitpath.sitevisit.services.VoiceChecklist.*;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

@ActiveProfiles("test")
@SpringBootTest(properties = {"app.openai.api-key=", "app.langfuse.enabled=false"})
@Transactional
class VoiceChecklistTest {
    @Autowired VoiceChecklist voice;
    @Autowired VisitService visits;
    @Autowired VisitOverrideService edits;
    @Autowired VisitPhotoService photos;
    @Autowired VisitChecklistService read;
    @Autowired ObjectMapper mapper;
    private UUID id;
    private String energy;
    private String competing;
    private UUID add(String name) {
        return visits.create(new VisitRequest(name,null,LocalDate.now(),name,"Trier",null,
                new VisitDetails("pv","13:00","14:00",null))).id();
    }
    private String field(String title) {
        return voice.brief(id).fields().stream().filter(f->f.label().contains(title)).findFirst().orElseThrow().id();
    }
    @BeforeEach void visit() {
        id=add("Alex");
        energy=field("smart energy");
        competing=field("Competing offer");
    }
    @Test void practiceLinkSeparatesTheDayAndTheSpokenSchedule() throws Exception {
        UUID day = UUID.randomUUID();
        var practice = visits.create(new VisitRequest("Tour", null, LocalDate.now(), "Riley", "Trier", null, null), day);
        assertThat(visits.list(null)).noneMatch(v -> v.id().equals(practice.id()));
        assertThat(visits.list(day)).containsExactly(practice);
        var start = mapper.createObjectNode().put("practiceDay", day.toString())
                .put("visit", practice.id().toString()).put("date", LocalDate.now().toString());
        var tools = new LiveTools(voice, visits, mapper, e -> {}, start);
        assertThat(tools.call("schedule", start).toString()).contains("Riley").doesNotContain("Alex");
        start.put("next", id.toString());
        assertThatThrownBy(() -> new LiveTools(voice, visits, mapper, e -> {}, start))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void schedule17IgnoresCancelledAndMissedNextStops() throws Exception {
        var other = add("Cancelled");
        var planned = Attendance.PLANNED;
        visits.attendance(other, planned, Attendance.CANCELLED);
        visits.attendance(id, planned, Attendance.MISSED);
        var start = mapper.valueToTree(Map.of("next", other, "date", LocalDate.now()));
        var tools = new LiveTools(voice, visits, mapper, e -> {}, start);
        assertThat(tools.editing()).isNull();
        assertThat(tools.call("schedule", start).toString())
                .contains("No selected stop").doesNotContain("Alex", "Cancelled");
    }

    @Test void appointmentPlanning10IsReadOnlyEvenWithExplicitSpokenConfirmation() throws Exception {
        var start = mapper.valueToTree(Map.of("next", id, "date", LocalDate.now()));
        var tools = new LiveTools(voice, visits, mapper, e -> {}, start);
        var before = visits.list(null);
        var registered = mapper.valueToTree(tools.session("test", "test", false))
                .at("/delegation/responses/tools").findValuesAsText("name");
        assertThat(registered).contains("schedule", "brief_next", "open_checklist")
                .doesNotContain("create_appointment", "create_visit");
        var args = mapper.createObjectNode().put("customerName", "Taylor")
                .put("visitDate", LocalDate.now().plusDays(1).toString()).put("confirmed", true);
        tools.heard("Schedule a new appointment for Taylor tomorrow. Yes, confirm.");
        assertThat(tools.call("schedule", args).toString()).contains("Alex").doesNotContain("Taylor");
        assertThat(tools.call("create_appointment", args)).isEqualTo("Unknown action");
        assertThat(visits.list(null)).isEqualTo(before);
    }

    @Test void checklistBeforeFirstVisitUsesTheSelectedStopWithoutStartingAVisit() throws Exception {
        var events = new ArrayList<Map<String, ?>>();
        var start = mapper.valueToTree(Map.of("next", id, "date", LocalDate.now()));
        var tools = new LiveTools(voice, visits, mapper, events::add, start);
        assertThat(tools.editing()).isEqualTo(id);
        assertThat(tools.call("work", start).toString()).contains("Alex");
        assertThat(tools.call("open_checklist", start).toString()).contains("Alex");
        assertThat(events).hasSize(1);
        assertThat(events.getFirst().get("type")).isEqualTo("checklist");
        assertThat(events.getFirst().get("visit")).isEqualTo(id);
        assertThat(read.exportChecklist(id).items()).isEmpty();
    }

    @Test void openingAnotherChecklistRequiresAnExplicitCustomerSwitch() throws Exception {
        var events = new ArrayList<Map<String, ?>>();
        UUID next=add("Blair");
        var tools = new LiveTools(voice, visits, mapper, events::add,
                mapper.valueToTree(Map.of("visit", id, "next", next, "date", LocalDate.now())));
        var args=mapper.valueToTree(Map.of("target", "next"));
        assertThat(tools.call("open_checklist",args).toString()).contains("askForConfirmation");
        assertThat(events).isEmpty();
        tools.heard("Yes, switch.");
        tools.call("open_checklist",args);
        assertThat(events.getLast().get("visit")).isEqualTo(next);
        assertThat(events.getLast().get("type")).isEqualTo("checklist");
        tools.call("finish",args);
        assertThat(events.getLast().get("type")).isEqualTo("end");
    }

    @Test void recognizesDirectCommandsAcrossTimedFragmentsAndIgnoresNegations() {
        var command = new VoiceCommands();
        assertThat(command.append(" Could you please ha",0,550)).isEqualTo(VoiceCommands.Action.NONE);
        assertThat(command.append("ng",550,700)).isEqualTo(VoiceCommands.Action.NONE);
        assertThat(command.append(" up?",700,940)).isEqualTo(VoiceCommands.Action.END);
        assertThat(command.append(" Open the check",2540,3050)).isEqualTo(VoiceCommands.Action.NONE);
        assertThat(command.append("list",3050,3120)).isEqualTo(VoiceCommands.Action.CHECKLIST);
        for (String phrase : List.of("Please hang up", "End this call.", "Stop", "Leg bitte auf!", "Bitte auflegen"))
            assertThat(new VoiceCommands().append(phrase,0,500)).as(phrase).isEqualTo(VoiceCommands.Action.END);
        for (String phrase : List.of("Don't hang up", "Can I hang up?", "stop asking", "next stop",
                "Don't open the checklist", "Stop the recording", "Nicht auflegen"))
            assertThat(new VoiceCommands().append(phrase,0,500)).as(phrase).isEqualTo(VoiceCommands.Action.NONE);
    }

    @Test void suppressesOnlyUnverifiedAssistantOutputWhileKeepingOperatorControlsLive() {
        var playback = new LiveVoice.Playback();
        var audio = mapper.createObjectNode().put("type", "session.output_audio.delta");
        var caption = mapper.createObjectNode().put("type", "session.output_transcript.delta");
        var user = mapper.createObjectNode().put("type", "session.input_transcript.delta").put("delta", "hang up");
        var start = mapper.createObjectNode().put("type", "session.delegation.created");
        var delegation = start.putObject("delegation").put("target", "responses").put("id", "first");
        assertThat(playback.suppress(audio, 0)).isFalse();
        assertThat(playback.suppress(start, 1)).isFalse();
        assertThat(playback.suppress(user, 2)).isFalse();
        assertThat(playback.suppress(audio, 3)).isTrue();
        assertThat(playback.suppress(caption, 4)).isTrue();
        assertThat(playback.suppress(mapper.createObjectNode().put("type", "response.event"), 5)).isFalse();

        delegation.put("id", "second");
        playback.suppress(start, 6);
        playback.finished("first");
        assertThat(playback.suppress(audio, 7)).isTrue();
        playback.finished("second");
        assertThat(playback.suppress(caption, 8)).isFalse();
        assertThat(playback.suppress(audio, 9)).isFalse();

        playback.suppress(start, 10);
        assertThat(playback.suppress(audio, java.time.Duration.ofSeconds(13).toNanos())).isFalse();
    }

    @Test void debriefPromptsStayBoundToOpenUnskippedFields() throws Exception {
        var tools = new LiveTools(voice, visits, mapper, e -> {},
                mapper.valueToTree(Map.of("visit", id, "date", LocalDate.now())));
        var empty = mapper.createObjectNode();
        var questions = mapper.valueToTree(tools.call("work", empty)).path("questions");
        for (var field : questions) assertThat(field.path("question").asText()).endsWith("?");
        assertThat(questions.findValuesAsText("question"))
                .contains("Can scaffolding be put up?", "Anything else to note about the building?")
                .noneMatch(q -> q.toLowerCase(Locale.ROOT).contains("roof access"));
        tools.call("skip", empty.put("id",field("Can scaffolding")));
        edits.override(id,energy,new ItemOverrideRequest("Yes",FillStatus.FILLED,null,"confirmed"));
        var refreshed = mapper.valueToTree(tools.call("work", empty));
        assertThat(refreshed.path("questions").findValuesAsText("id")).doesNotContain(energy,field("Can scaffolding"));
        assertThat(refreshed.path("answered").get(0).path("question").asText("")).isEmpty();
    }

    @Test void roofAccessAndScaffoldingAreDistinctAndUndoTogether() throws Exception {
        var events = new ArrayList<Map<String, ?>>();
        var tools = new LiveTools(voice, visits, mapper, events::add,
                mapper.valueToTree(Map.of("visit", id, "date", LocalDate.now())));
        var access = field("More information about the building");
        var scaffold = field("Can scaffolding");
        String route = "Roof access is through the garden gate";
        tools.heard(route);
        var invalid = tools.call("save", mapper.valueToTree(Map.of("edits", List.of(
                new Edit(scaffold, List.of("Yes"), route)))));
        assertThat(invalid.toString()).contains("Nothing saved");
        assertThat(events.getLast().get("type")).isEqualTo("notice");
        assertThat(read.exportChecklist(id).items()).isEmpty();
        String decision = "Scaffolding cannot be put up";
        tools.heard(". " + decision);
        tools.call("save", mapper.valueToTree(Map.of("edits", List.of(
                new Edit(access, List.of(route), route), new Edit(scaffold, List.of("No"), decision)))));
        var items = read.exportChecklist(id).items();
        assertThat(items.get(access).value()).isEqualTo(route);
        assertThat(items.get(access).note()).contains(route).doesNotContain(decision);
        assertThat(items.get(scaffold).value()).isEqualTo("No");
        assertThat(items.get(scaffold).note()).contains(decision);
        tools.call("undo", mapper.createObjectNode());
        assertThat(read.exportChecklist(id).items()).isEmpty();
    }

    @Test void visibleScopedChoicesOnlyAndVerbatimOperatorEvidence() {
        var fields=voice.brief(id).fields();
        assertThat(fields).noneMatch(f->f.label().contains("Meter number") || f.label().contains("hot water")
                || f.label().contains("date of birth") || f.type().equals("Image") || f.type().equals("Signature"));
        var result=voice.save(id,List.of(new Edit(energy,List.of("Yes"),"I agree"),
                new Edit(competing,List.of("Maybe"),"Maybe")),Set.of(),Map.of(),"Maybe, I really don't know.");
        assertThat(result.changed()).isEmpty();
        assertThat(result.undo()).isNull();
        assertThat(VoiceChecklist.containsQuote("yesterday","yes")).isFalse();
    }
    @Test void voiceSavesResolvePhotoChecksAndUndoDoesNotReplaceNewerOnes() throws Exception {
        var png = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(
                new java.awt.image.BufferedImage(24, 24, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", png);
        photos.uploadPhoto(id, "first.png", "image/png", png.toByteArray(), false);
        photos.uploadPhoto(id, "later.png", "image/png", png.toByteArray(), false);
        var first = new ItemReminder(ItemReminder.CHECK_PHOTO, "first.png");
        var later = new ItemReminder(ItemReminder.CHECK_PHOTO, "later.png");
        edits.remind(id, energy, first);
        edits.remind(id, competing, first);
        var turn = voice.save(id, List.of(new Edit(energy, List.of("Yes"), "Yes"),
                new Edit(competing, List.of("No"), "no other offer")),
                Set.of(), Map.of(), "Yes, no other offer.");
        assertThat(read.checklist(id).fieldReminders()).isEmpty();
        edits.remind(id, competing, later);
        voice.undo(turn.undo());
        assertThat(read.checklist(id).fieldReminders()).containsEntry(energy, first).containsEntry(competing, later);
    }
    @Test void undoWholeUtteranceWithoutRollingBackATeammate() {
        var turn=voice.save(id,List.of(new Edit(energy,List.of("Yes"),"Yes"),new Edit(competing,List.of("No"),"no other offer")),
                Set.of(),Map.of(),"Yes, no other offer. More unrelated conversation.");
        assertThat(turn.changed()).hasSize(2);
        var saved=read.exportChecklist(id).items();
        assertThat(saved.get(energy).note()).contains("Yes").doesNotContain("unrelated");
        edits.override(id,energy,new ItemOverrideRequest("Yes",FillStatus.FILLED,null,"verified by installer"));
        var undo=voice.undo(turn.undo());
        assertThat(undo.skipped()).hasSize(1);
        assertThat(read.exportChecklist(id).items()).doesNotContainKey(competing);
        assertThat(read.exportChecklist(id).items().get(energy).note()).isEqualTo("verified by installer");
    }
    @Test void correctionRestoresExactPriorValueAndThenOriginal() {
        var first=voice.save(id,List.of(new Edit(energy,List.of("Yes"),"Yes")),Set.of(),Map.of(),"Yes").undo();
        var correction=List.of(new Edit(energy,List.of("No"),"actually no"));
        assertThat(voice.save(id,correction,Set.of(),Map.of(),"actually no").changed()).isEmpty();
        var second=voice.save(id,correction,Set.of(first.token()),Map.of(),"actually no").undo();
        assertThat(voice.undo(second).changed().getFirst()).endsWith("restored to Yes");
        assertThat(read.exportChecklist(id).items().get(energy).value()).isEqualTo("Yes");
        voice.undo(first);
        assertThat(read.exportChecklist(id).items()).doesNotContainKey(energy);
    }
    @Test void lookupNeverRedirectsEditsAndSwitchRequiresANewConfirmation() throws Exception {
        UUID other=add("Blair");
        var tools=new LiveTools(voice,visits,mapper, event->{},mapper.valueToTree(Map.of("visit",id,"next",other,"date",LocalDate.now())));
        var args=mapper.valueToTree(Map.of("target","next"));
        tools.heard("Tell me about the next job");
        assertThat(tools.call("brief_next",args).toString()).contains("Blair");
        assertThat(tools.call("work",args).toString()).contains("Alex");
        assertThat(tools.call("switch_visit",args).toString()).contains("askForConfirmation");
        assertThat(tools.call("switch_visit",args).toString()).contains("askForConfirmation");
        tools.heard(" Yes, actually no.");
        assertThat(tools.call("switch_visit",args).toString()).contains("askForConfirmation");
        tools.heard(" No.");
        assertThat(tools.call("switch_visit",args).toString()).contains("askForConfirmation");
        tools.heard(" Yes, switch.");
        assertThat(tools.call("switch_visit",args).toString()).contains("Blair");
    }

    @Test void reconnectChecksServerStateWithoutReplayingOrReadingBackTheWrite() throws Exception {
        var events = new ArrayList<Map<String, ?>>();
        var start=mapper.valueToTree(Map.of("visit",id,"date",LocalDate.now()));
        var tools=new LiveTools(voice,visits,mapper,events::add,start);
        tools.heard("Yes, they want that.");
        tools.call("save",mapper.valueToTree(Map.of("edits",List.of(new Edit(energy,List.of("Yes"),"Yes")))));
        assertThat(events.getFirst().get("type")).isEqualTo("pending");
        edits.override(id,energy,new ItemOverrideRequest("No",FillStatus.FILLED,null,"checked after disconnect"));
        var resume=mapper.valueToTree(Map.of("visit",id,"date",LocalDate.now(),"resume",true,"check",events.getFirst().get("fields")));
        var session = new LiveTools(voice,visits,mapper,events::add,resume).session("live","delegate",false);
        assertThat(events.getLast().get("type")).isEqualTo("checked");
        assertThat(events.getLast().get("text")).isEqualTo("");
        assertThat(session.get("input").toString()).doesNotContain("= No", "Checklist refreshed");
        assertThat(read.exportChecklist(id).items().get(energy).note()).isEqualTo("checked after disconnect");

        var unresolved = mapper.valueToTree(Map.of("visit",id,"date",LocalDate.now(),"resume",true,
                "check", List.of(energy,competing)));
        new LiveTools(voice,visits,mapper,events::add,unresolved).session("live","delegate",false);
        assertThat(events.getLast().get("text").toString()).contains("Competing offer").doesNotContain("smart energy");
    }

    @Test void editsAndUndoKeepValuesAvailableOnlyForRequestedReadback() throws Exception {
        var tools = new LiveTools(voice, visits, mapper, e -> {},
                mapper.valueToTree(Map.of("visit", id, "date", LocalDate.now())));
        String notes = field("More information about the building");
        for (String line : List.of("Roof access via the garden", "Roof access via the courtyard")) {
            tools.heard(line);
            var result = mapper.valueToTree(tools.call("save", mapper.valueToTree(Map.of("edits",
                    List.of(new Edit(notes, List.of(line), line))))));
            assertThat(result.path("ok").asBoolean()).isTrue();
            assertThat(result.toString()).doesNotContain("garden", "courtyard", "Saved");
            assertThat(read.exportChecklist(id).items().get(notes).value()).isEqualTo(line);
        }
        var undo = mapper.valueToTree(tools.call("undo", mapper.createObjectNode()));
        assertThat(undo.path("ok").asBoolean()).isTrue();
        assertThat(undo.toString()).doesNotContain("garden", "courtyard", "restored");
        var readback = mapper.valueToTree(tools.call("work", mapper.createObjectNode()));
        assertThat(readback.path("answered").get(0).path("answer").asText()).isEqualTo("Roof access via the garden");
    }

    @Test void routineAnswersRefreshQuietlyButPartialChangesStillWarn() throws Exception {
        var events = new ArrayList<Map<String, ?>>();
        var tools = new LiveTools(voice, visits, mapper, events::add,
                mapper.valueToTree(Map.of("visit", id, "date", LocalDate.now())));
        tools.heard("Yes");
        var answer = mapper.valueToTree(tools.call("save", mapper.valueToTree(Map.of("edits",
                List.of(new Edit(energy, List.of("Yes"), "Yes"))))));
        assertThat(answer.path("ok").asBoolean()).isTrue();
        assertThat(answer.path("upNext").get(0).path("question").asText()).endsWith("?");
        assertThat(events).containsExactly(Map.of("type","pending","visit",id,"fields",List.of(energy)),
                Map.of("type","change","visit",id));

        events.clear();
        tools.heard("Actually no");
        var partial = mapper.valueToTree(tools.call("save", mapper.valueToTree(Map.of("edits", List.of(
                new Edit(energy, List.of("No"), "no"), new Edit(competing, List.of("Yes"), "yes"))))));
        assertThat(partial.path("ok").asBoolean(true)).isFalse();
        assertThat(partial.path("unchanged").get(0).asText()).isEqualTo(competing);
        assertThat(partial.toString()).doesNotContain("smart energy");
        assertThat(events).extracting(e -> e.get("type").toString()).containsExactly("pending","change","notice");
        assertThat(read.exportChecklist(id).items().get(energy).value()).isEqualTo("No");
        assertThat(read.exportChecklist(id).items()).doesNotContainKey(competing);
    }

    @Test void confirmReplacementOnlyWithFreshSpeech() throws Exception {
        edits.override(id,energy,new ItemOverrideRequest("Yes",FillStatus.FILLED,null,"operator"));
        var tools=new LiveTools(voice,visits,mapper,event->{},mapper.valueToTree(Map.of("visit",id,"date",LocalDate.now())));
        var args=mapper.valueToTree(Map.of("edits",List.of(new Edit(energy,List.of("No"),"want no"))));
        tools.heard("Yes, for this field I want no");
        assertThat(tools.call("save",args).toString()).contains("askForConfirmation");
        tools.heard(" Wait.");
        assertThat(tools.call("save",args).toString()).contains("askForConfirmation");
        assertThat(read.exportChecklist(id).items().get(energy).value()).isEqualTo("Yes");
        tools.heard(" Yes, please.");
        assertThat(mapper.valueToTree(tools.call("save",args)).path("ok").asBoolean()).isTrue();
        assertThat(read.exportChecklist(id).items().get(energy).value()).isEqualTo("No");
    }
}
