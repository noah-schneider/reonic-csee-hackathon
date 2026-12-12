package de.pitpath.sitevisit.controllers;

import de.pitpath.sitevisit.exceptions.GlobalExceptionHandler;
import de.pitpath.sitevisit.exceptions.types.RootException;
import de.pitpath.sitevisit.responses.ChecklistDraftResponse;
import de.pitpath.sitevisit.services.ChecklistDraftService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ChecklistDraftControllerTest {
    private ChecklistDraftService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        service = mock(ChecklistDraftService.class);
        mvc = MockMvcBuilders.standaloneSetup(new ChecklistDraftController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void returnsDraftShapeWithoutCreatingTemplate() throws Exception {
        when(service.draft("Klingeln")).thenReturn(new ChecklistDraftResponse("Besuch", List.of(
                new ChecklistDraftResponse.Task("Klingeln", "", "Checkbox", true, List.of(), 0))));
        mvc.perform(post("/api/v1/checklists/draft").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"prompt\":\"Klingeln\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Besuch"))
                .andExpect(jsonPath("$.tasks[0].type").value("Checkbox"))
                .andExpect(jsonPath("$.tasks[0].options").isEmpty())
                .andExpect(jsonPath("$.tasks[0].maxAttachments").value(0))
                .andExpect(jsonPath("$.id").doesNotExist());
        verify(service).draft("Klingeln");
        verifyNoMoreInteractions(service);
    }

    @Test
    void rejectsMissingBlankNonStringAndOversizedPromptAtBoundary() throws Exception {
        for (String body : List.of("{}", "{\"prompt\":null}", "{\"prompt\":\" \"}", "{\"prompt\":42}",
                "{\"prompt\":\"" + "x".repeat(12001) + "\"}")) {
            mvc.perform(post("/api/v1/checklists/draft").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(service);
    }

    @Test
    void acceptsNamedFilePartAndReturnsText() throws Exception {
        when(service.transcribe(any())).thenReturn("Drei Fotos aufnehmen.");
        var file = new MockMultipartFile("file", "voice.webm", "audio/webm", new byte[]{1, 2});
        mvc.perform(multipart("/api/v1/checklists/transcribe").file(file))
                .andExpect(status().isOk()).andExpect(jsonPath("$.text").value("Drei Fotos aufnehmen."));
        verify(service).transcribe(file);
    }

    @Test
    void rejectsMissingAudioPartAndUsesProblemDetailsForSafeErrors() throws Exception {
        mvc.perform(multipart("/api/v1/checklists/transcribe"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
        when(service.transcribe(any())).thenThrow(new RootException(HttpStatus.PAYLOAD_TOO_LARGE,
                "Choose a recording of up to 15 MiB."));
        mvc.perform(multipart("/api/v1/checklists/transcribe")
                        .file(new MockMultipartFile("file", new byte[]{1})))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.detail").value("Choose a recording of up to 15 MiB."));
    }
}
