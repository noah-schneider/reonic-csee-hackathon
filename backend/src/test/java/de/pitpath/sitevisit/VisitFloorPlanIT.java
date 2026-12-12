package de.pitpath.sitevisit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static de.pitpath.sitevisit.services.FloorPlanFilesTest.raster;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class VisitFloorPlanIT {

    private static final String API = "/api/v1";
    private static final byte[] SVG = """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 400 300">
              <rect x="10" y="10" width="380" height="280" fill="none" stroke="#1b1d20"/>
              <text x="200" y="150">Living room 4.20 m</text>
            </svg>
            """.getBytes(StandardCharsets.UTF_8);
    @TempDir static Path storageDir;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.content-storage.local-dir", storageDir::toString);
    }

    @Test
    void storesServesAndDeletesFloorPlansWithoutAnalysingThem() throws Exception {
        String path = API + "/visits/" + body(mvc.perform(post(API + "/visits").contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"Floor plan visit\"}")).andExpect(status().isCreated()).andReturn()).path("id").asText();
        mvc.perform(get(path + "/floor-plans")).andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());

        // The client's content type is ignored. The server identifies the file by its bytes.
        JsonNode svg = body(mvc.perform(multipart(path + "/floor-plans")
                        .file(new MockMultipartFile("file", "Ground floor.svg", "application/octet-stream", SVG)))
                .andExpect(status().isCreated()).andReturn());
        assertThat(svg.path("contentType").asText()).isEqualTo("image/svg+xml");
        assertThat(svg.path("width").asInt()).isEqualTo(400);
        assertThat(svg.path("height").asInt()).isEqualTo(300);
        String svgUrl = svg.path("contentUrl").asText();
        String etag = "\"" + svg.path("sha256").asText() + "\"";
        mvc.perform(get(svgUrl)).andExpect(status().isOk()).andExpect(content().bytes(SVG))
                .andExpect(content().contentType("image/svg+xml"))
                .andExpect(header().string("ETag", etag))
                .andExpect(header().string("Content-Security-Policy", containsString("sandbox")))
                .andExpect(header().string("Content-Disposition", containsString("inline")));
        mvc.perform(get(svgUrl).header("If-None-Match", etag)).andExpect(status().isNotModified());

        byte[] png = raster("png", 64, 48);
        JsonNode sketch = body(mvc.perform(multipart(path + "/floor-plans")
                        .file(new MockMultipartFile("file", "sketch.png", "image/png", png)))
                .andExpect(status().isCreated()).andReturn());
        mvc.perform(get(sketch.path("contentUrl").asText())).andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_PNG)).andExpect(content().bytes(png));
        // A retried upload does not create a second copy.
        mvc.perform(multipart(path + "/floor-plans").file(new MockMultipartFile("file", "again.png", "image/png", png)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.id").value(sketch.path("id").asText()));
        mvc.perform(get(path + "/floor-plans")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].filename").value("Ground floor.svg"))
                .andExpect(jsonPath("$[1].filename").value("sketch.png"));

        // Floor plans are neither visit photos nor checklist evidence, and queue no analysis.
        mvc.perform(get(path + "/photos")).andExpect(jsonPath("$").isEmpty());
        mvc.perform(get(path + "/runs")).andExpect(jsonPath("$").isEmpty());
        mvc.perform(get(path + "/checklist")).andExpect(status().isOk()).andExpect(jsonPath("$.photos").isEmpty());

        mvc.perform(multipart(path + "/floor-plans").file(new MockMultipartFile("file", "notes.txt", "text/plain",
                "Living room".getBytes()))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Upload the floor plan as SVG, PNG or JPEG"));
        mvc.perform(multipart(path + "/floor-plans").file(new MockMultipartFile("file", "x.svg", "image/svg+xml",
                "<svg xmlns=\"http://www.w3.org/2000/svg\" onload=\"alert(1)\"/>".getBytes())))
                .andExpect(status().isBadRequest());

        mvc.perform(delete(path + "/floor-plans/" + svg.path("id").asText())).andExpect(status().isNoContent());
        mvc.perform(get(svgUrl)).andExpect(status().isNotFound());
        mvc.perform(delete(path + "/floor-plans/" + svg.path("id").asText())).andExpect(status().isNotFound());
        mvc.perform(get(path + "/floor-plans")).andExpect(jsonPath("$.length()").value(1));

        // Deleting the visit removes the remaining floor plan file too.
        mvc.perform(delete(path)).andExpect(status().isNoContent());
        mvc.perform(get(path + "/floor-plans")).andExpect(status().isNotFound());
        try (var files = Files.walk(storageDir)) {
            assertThat(files.filter(Files::isRegularFile).toList()).isEmpty();
        }
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsByteArray());
    }
}
