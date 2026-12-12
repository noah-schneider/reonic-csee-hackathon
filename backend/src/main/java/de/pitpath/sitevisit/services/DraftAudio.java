package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import de.pitpath.sitevisit.exceptions.types.RootException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.multipart.MultipartFile;

/** Bounded in-memory container validation. Decoding remains the transcription provider's responsibility. */
final class DraftAudio {
    static final int MAX_BYTES = 15 * 1024 * 1024;
    private static final Map<String, Set<String>> CONTENT_TYPES = Map.of(
            "webm", Set.of("audio/webm", "video/webm"),
            "mp4", Set.of("audio/mp4", "video/mp4", "audio/m4a", "audio/x-m4a"),
            "wav", Set.of("audio/wav", "audio/wave", "audio/x-wav", "audio/vnd.wave"),
            "mp3", Set.of("audio/mpeg", "audio/mp3", "audio/mpga", "audio/x-mp3"),
            "mpeg", Set.of("audio/mpeg", "video/mpeg"),
            "ogg", Set.of("audio/ogg", "video/ogg", "application/ogg"),
            "flac", Set.of("audio/flac", "audio/x-flac")
    );

    private DraftAudio() {}

    record Input(byte[] bytes, String filename, String contentType) {}

    static Input read(MultipartFile file) {
        if (file == null || file.isEmpty()) throw new BadRequestException("Choose a recording.");
        if (file.getSize() > MAX_BYTES) throw tooLarge();
        byte[] bytes;
        try (InputStream stream = file.getInputStream()) {
            bytes = stream.readNBytes(MAX_BYTES + 1);
        } catch (IOException error) {
            throw new BadRequestException("Could not read the recording. Select it again.");
        }
        if (bytes.length > MAX_BYTES) throw tooLarge();
        if (bytes.length == 0) throw new BadRequestException("The recording is empty.");
        String format = format(bytes);
        if (format == null) throw unsupported();
        String supplied = file.getContentType();
        if (supplied != null && !supplied.isBlank()) {
            String mime;
            try {
                MediaType parsed = MediaType.parseMediaType(supplied);
                mime = (parsed.getType() + "/" + parsed.getSubtype()).toLowerCase(Locale.ROOT);
            } catch (IllegalArgumentException error) {
                throw unsupported();
            }
            if (!"application/octet-stream".equals(mime) && !CONTENT_TYPES.get(format).contains(mime)) throw unsupported();
        }
        String mime = switch (format) {
            case "mp4" -> "audio/mp4";
            case "mp3", "mpeg" -> "audio/mpeg";
            default -> "audio/" + format;
        };
        // A fixed basename avoids forwarding user paths, names, or header characters.
        return new Input(bytes, "voice-note." + format, mime);
    }

    private static String format(byte[] data) {
        if (data.length >= 44 && (at(data, 0, "RIFF") || at(data, 0, "RF64")) && at(data, 8, "WAVE")) return "wav";
        if (data.length >= 42 && at(data, 0, "fLaC")) return "flac";
        if (data.length >= 28 && at(data, 0, "OggS") && data[4] == 0) return "ogg";
        if (data.length >= 16 && (data[0] & 255) == 0x1a && (data[1] & 255) == 0x45
                && (data[2] & 255) == 0xdf && (data[3] & 255) == 0xa3) {
            for (int offset = 4; offset < Math.min(data.length - 3, 4096); offset++) {
                if (at(data, offset, "webm")) return "webm";
            }
        }
        if (data.length >= 16 && at(data, 4, "ftyp")) {
            long boxSize = ((long) (data[0] & 255) << 24) | ((long) (data[1] & 255) << 16)
                    | ((long) (data[2] & 255) << 8) | (data[3] & 255);
            if (boxSize >= 12 && boxSize <= data.length) return "mp4";
        }
        if (data.length >= 10 && at(data, 0, "ID3") && data[3] >= 2 && data[3] <= 4) return "mp3";
        if (data.length >= 4 && (data[0] & 255) == 255 && (data[1] & 0xe0) == 0xe0
                && (data[1] & 6) != 0 && (data[2] & 0xf0) != 0 && (data[2] & 0xf0) != 0xf0
                && (data[2] & 0x0c) != 0x0c) return "mp3";
        if (data.length >= 16 && data[0] == 0 && data[1] == 0 && data[2] == 1 && (data[3] & 255) == 0xba) return "mpeg";
        return null;
    }

    private static boolean at(byte[] bytes, int start, String expected) {
        byte[] signature = expected.getBytes(StandardCharsets.US_ASCII);
        if (start + signature.length > bytes.length) return false;
        for (int i = 0; i < signature.length; i++) if (bytes[start + i] != signature[i]) return false;
        return true;
    }

    private static RootException tooLarge() {
        return new RootException(HttpStatus.PAYLOAD_TOO_LARGE, "Choose a recording of up to 15 MiB.");
    }

    private static RootException unsupported() {
        return new RootException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                "Choose a WebM, MP4, M4A, WAV, MP3, MPEG, OGG or FLAC recording.");
    }
}
