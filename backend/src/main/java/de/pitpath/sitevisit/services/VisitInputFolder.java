package de.pitpath.sitevisit.services;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.pitpath.sitevisit.pipeline.PipelineModels.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class VisitInputFolder {

    private static final long MAX_FILE_BYTES = 50L * 1024 * 1024;
    private final ObjectMapper mapper;

    public record Input(TranscriptDocument transcript, List<PhotoFile> photos, List<ExtraDocument> extraDocuments) {}
    public record PhotoFile(String filename, String contentType, byte[] bytes) {}

    public Input read(Path input) throws IOException {
        if (!Files.isDirectory(input, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Visit input directory not found");
        Path transcriptPath = input.resolve("transcript.json");
        TranscriptDocument transcript = regularFile(transcriptPath)
                ? mapper.readValue(readBytes(transcriptPath), TranscriptDocument.class) : null;
        List<PhotoFile> photos = new java.util.ArrayList<>();
        for (Path photo : files(input.resolve("photos"))) {
            String name = photo.getFileName().toString();
            String mime = imageType(name);
            if (mime != null) photos.add(new PhotoFile(name, mime, readBytes(photo)));
        }
        List<ExtraDocument> documents = new java.util.ArrayList<>();
        for (Path file : files(input.resolve("extra"))) {
            String name = file.getFileName().toString();
            if (name.matches("(?i).+\\.(txt|md|csv|eml)")) {
                documents.add(new ExtraDocument("extra/" + name, "document",
                        new String(readBytes(file), java.nio.charset.StandardCharsets.UTF_8)));
            }
        }
        return new Input(transcript, List.copyOf(photos), List.copyOf(documents));
    }

    private static byte[] readBytes(Path path) throws IOException {
        if (Files.size(path) > MAX_FILE_BYTES) throw new IOException("Visit input file exceeds 50 MB");
        try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes((int) MAX_FILE_BYTES + 1);
            if (bytes.length > MAX_FILE_BYTES) throw new IOException("Visit input file exceeds 50 MB");
            return bytes;
        }
    }

    private static List<Path> files(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return List.of();
        try (var stream = Files.list(directory)) {
            return stream.filter(VisitInputFolder::regularFile).sorted().toList();
        }
    }

    private static boolean regularFile(Path file) {
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && !file.getFileName().toString().startsWith(".");
    }

    private static String imageType(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".webp")) return "image/webp";
        return null;
    }
}
