package de.pitpath.sitevisit.services;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.pitpath.sitevisit.ai.OpenAiClient;
import de.pitpath.sitevisit.config.OpenAiProperties;
import de.pitpath.sitevisit.exceptions.types.RootException;
import de.pitpath.sitevisit.observability.TraceContext;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.client.HttpClientErrorException;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ChecklistDraftServiceTest {
    private final ObjectMapper json = new ObjectMapper();
    private OpenAiClient client;
    private ChecklistDraftService service;

    @BeforeEach
    void setUp() {
        client = mock(OpenAiClient.class);
        when(client.isConfigured()).thenReturn(true);
        service = new ChecklistDraftService(client, new OpenAiProperties(null, null,
                "text-model", null, null, "audio-model", "low", 10, 1, null, null, true, null, null));
    }

    private ObjectNode valid() throws Exception {
        return (ObjectNode) json.readTree("""
                {"name":"Zähler aufnehmen","tasks":[
                  {"title":"Foto 1/3","description":"Zähler fotografieren","type":"Image","required":true,"options":[],"maxAttachments":1},
                  {"title":"Foto 2/3","description":"Zähler fotografieren","type":"Image","required":true,"options":[],"maxAttachments":1},
                  {"title":"Foto 3/3","description":"Zähler fotografieren","type":"Image","required":true,"options":[],"maxAttachments":1},
                  {"title":"Klingeln","description":"","type":"Checkbox","required":true,"options":[],"maxAttachments":0},
                  {"title":"Bauart","description":"","type":"Radio","required":false,"options":["A","B"],"maxAttachments":0}
                ]}
                """);
    }

    private void answer(JsonNode response) {
        when(client.chatJson(anyString(), anyString(), anyString(), anyString(), anyMap(),
                anyString(), any(), anyString(), isNull())).thenReturn(response);
    }

    @Test
    void preservesPhotoSlotsAndSimpleTodosAndUsesStrictUncachedUntracedRequest() throws Exception {
        answer(valid());
        var result = service.draft("  Bitte 3 Fotos vom Zähler, klingeln und Bauart A oder B fragen.  ");
        assertThat(result.tasks()).hasSize(5);
        assertThat(result.tasks().subList(0, 3)).allSatisfy(task -> {
            assertThat(task.type()).isEqualTo("Image");
            assertThat(task.maxAttachments()).isEqualTo(1);
        });
        assertThat(result.tasks().get(3).options()).isEmpty();
        assertThat(result.tasks().get(3).type()).isEqualTo("Checkbox");
        assertThat(result.tasks().get(4).required()).isFalse();
        ArgumentCaptor<String> system = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<TraceContext> trace = ArgumentCaptor.forClass(TraceContext.class);
        verify(client).chatJson(eq("text-model"), system.capture(),
                eq("Bitte 3 Fotos vom Zähler, klingeln und Bauart A oder B fragen."), eq("checklist_draft"),
                eq(ChecklistDraftService.schema()), eq("low"), trace.capture(), eq("checklist-draft"), isNull());
        assertThat(trace.getValue().isActive()).isFalse();
        assertThat(system.getValue()).contains("Preserve explicit counts", "German by default", "Never request or collect signatures");
        JsonNode schema = json.valueToTree(ChecklistDraftService.schema());
        assertThat(schema.path("additionalProperties").booleanValue()).isFalse();
        assertThat(schema.path("properties").path("tasks").path("maxItems").intValue()).isEqualTo(80);
        assertThat(schema.path("properties").path("tasks").path("items").path("additionalProperties").booleanValue()).isFalse();
        verify(client).isConfigured();
        verifyNoMoreInteractions(client);
    }

    @Test
    void rejectsBlankOrOversizedInputBeforeAnyAiCall() {
        for (String prompt : new String[]{null, " \n\t", "x".repeat(12001)}) {
            assertThatThrownBy(() -> service.draft(prompt)).isInstanceOfSatisfying(RootException.class,
                    error -> assertThat(error.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        verifyNoInteractions(client);
    }

    @Test
    void rejectsInvalidOutputRatherThanSavingTruncatingOrCoercingIt() throws Exception {
        List<Consumer<ObjectNode>> invalid = List.of(
                node -> node.put("saved", true),
                node -> node.put("name", " "),
                node -> node.put("name", "x".repeat(161)),
                node -> node.put("name", "PV\nvisit"),
                node -> ((ObjectNode) node.path("tasks").get(0)).put("title", "Test\nvalue"),
                node -> ((ObjectNode) node.path("tasks").get(0)).put("type", "Signature"),
                node -> ((ObjectNode) node.path("tasks").get(0)).put("required", "true"),
                node -> ((ObjectNode) node.path("tasks").get(0)).put("maxAttachments", 51),
                node -> ((ObjectNode) node.path("tasks").get(0)).put("maxAttachments", 1.5),
                node -> ((ObjectNode) node.path("tasks").get(0)).put("description", "x".repeat(1501)),
                node -> ((ObjectNode) node.path("tasks").get(3)).put("maxAttachments", 1),
                node -> ((ObjectNode) node.path("tasks").get(3)).putArray("options").add("Only one"),
                node -> ((ObjectNode) node.path("tasks").get(4)).putArray("options").add("A").add("a"),
                node -> ((ObjectNode) node.path("tasks").get(4)).putArray("options"),
                node -> ((ObjectNode) node.path("tasks").get(0)).put("id", "invented"),
                node -> ((ObjectNode) node.path("tasks").get(0)).putNull("title")
        );
        for (Consumer<ObjectNode> change : invalid) {
            ObjectNode node = valid();
            change.accept(node);
            assertThatThrownBy(() -> ChecklistDraftService.validateDraft(node)).isInstanceOfSatisfying(RootException.class,
                    error -> assertThat(error.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY));
        }
        ObjectNode tooMany = valid();
        var tasks = tooMany.putArray("tasks");
        for (int i = 0; i < 81; i++) tasks.add(valid().path("tasks").get(0));
        assertThatThrownBy(() -> ChecklistDraftService.validateDraft(tooMany)).isInstanceOf(RootException.class);
    }

    @Test
    void allowsFreeTextMultipleChoiceAndBoundedImageAttachmentCounts() throws Exception {
        ObjectNode node = valid();
        ((ObjectNode) node.path("tasks").get(0)).put("maxAttachments", 50);
        ((ObjectNode) node.path("tasks").get(3)).put("type", "Freetext");
        ((ObjectNode) node.path("tasks").get(4)).put("type", "Checkbox");
        assertThat(ChecklistDraftService.validateDraft(node).tasks()).hasSize(5);
    }

    @Test
    void emptyDraftAsksForUsableInput() throws Exception {
        ObjectNode node = valid();
        node.putArray("tasks");
        answer(node);
        assertThatThrownBy(() -> service.draft("Hallo")).isInstanceOfSatisfying(RootException.class,
                error -> assertThat(error.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));
    }

    @Test
    void unavailableConfigurationAndProviderErrorsExposeNoContents() {
        when(client.isConfigured()).thenReturn(false);
        assertThatThrownBy(() -> service.draft("Frage nach dem Namen")).isInstanceOfSatisfying(RootException.class,
                error -> assertThat(error.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        when(client.isConfigured()).thenReturn(true);
        when(client.chatJson(anyString(), anyString(), anyString(), anyString(), anyMap(),
                anyString(), any(), anyString(), isNull())).thenThrow(new IllegalStateException("private upstream body"));
        assertThatThrownBy(() -> service.draft("private prompt")).isInstanceOfSatisfying(RootException.class, error -> {
            assertThat(error.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
            assertThat(error.getMessage()).doesNotContain("private");
            assertThat(error.getCause()).isNull();
        });
    }

    @Test
    void transcribesWithoutCacheAndWithoutForwardingOriginalFilename() {
        when(client.transcribeAudio(eq("audio-model"), any(), eq("voice-note.wav"), eq("audio/wav"),
                any(), eq("checklist-transcription"), eq(false))).thenReturn("  Drei Fotos vom Zähler.  ");
        var file = new MockMultipartFile("file", "../../private-name.wav", "audio/wav", DraftAudioTest.wav());
        assertThat(service.transcribe(file)).isEqualTo("Drei Fotos vom Zähler.");
        ArgumentCaptor<TraceContext> trace = ArgumentCaptor.forClass(TraceContext.class);
        verify(client).transcribeAudio(eq("audio-model"), eq(DraftAudioTest.wav()), eq("voice-note.wav"), eq("audio/wav"),
                trace.capture(), eq("checklist-transcription"), eq(false));
        assertThat(trace.getValue().isActive()).isFalse();
    }

    @Test
    void rejectsEmptyOrOverlongSpeechAndMapsDecodeFailuresSafely() {
        var file = new MockMultipartFile("file", "voice.wav", "audio/wav", DraftAudioTest.wav());
        for (String response : List.of("  ", "x".repeat(12001))) {
            when(client.transcribeAudio(anyString(), any(), anyString(), anyString(), any(), anyString(), eq(false))).thenReturn(response);
            assertThatThrownBy(() -> service.transcribe(file)).isInstanceOfSatisfying(RootException.class,
                    error -> assertThat(error.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));
        }
        var provider = HttpClientErrorException.create(HttpStatus.BAD_REQUEST, "private upstream body", HttpHeaders.EMPTY,
                "private content".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        when(client.transcribeAudio(anyString(), any(), anyString(), anyString(), any(), anyString(), eq(false)))
                .thenThrow(new IllegalStateException("private content", provider));
        assertThatThrownBy(() -> service.transcribe(file)).isInstanceOfSatisfying(RootException.class, error -> {
            assertThat(error.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
            assertThat(error.getMessage()).doesNotContain("private");
            assertThat(error.getCause()).isNull();
        });
    }

    @Test
    void invalidAudioNeverReachesAi() {
        assertThatThrownBy(() -> service.transcribe(new MockMultipartFile("file", "not.wav", "audio/wav", new byte[]{1, 2, 3})))
                .isInstanceOfSatisfying(RootException.class,
                        error -> assertThat(error.getStatus()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE));
        verifyNoInteractions(client);
    }
}
