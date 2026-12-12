package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.exceptions.types.RootException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DraftAudioTest {
    static byte[] wav() {
        byte[] bytes = new byte[46];
        put(bytes, 0, "RIFF");
        bytes[4] = 38;
        put(bytes, 8, "WAVEfmt ");
        bytes[16] = 16;
        bytes[20] = 1;
        bytes[22] = 1;
        bytes[24] = 0x40;
        bytes[25] = 0x1f;
        bytes[28] = (byte) 0x80;
        bytes[29] = 0x3e;
        bytes[32] = 2;
        bytes[34] = 16;
        put(bytes, 36, "data");
        bytes[40] = 2;
        return bytes;
    }

    private static void put(byte[] bytes, int offset, String value) {
        byte[] text = value.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(text, 0, bytes, offset, text.length);
    }

    @Test
    void acceptsSupportedContainerSignaturesAndBrowserCodecParameters() {
        byte[] webm = new byte[32];
        System.arraycopy(new byte[]{0x1a, 0x45, (byte) 0xdf, (byte) 0xa3}, 0, webm, 0, 4);
        put(webm, 10, "webm");
        byte[] mp4 = new byte[32];
        mp4[3] = 24;
        put(mp4, 4, "ftypM4A ");
        byte[] mp3 = new byte[32];
        put(mp3, 0, "ID3");
        mp3[3] = 4;
        byte[] ogg = new byte[32];
        put(ogg, 0, "OggS");
        byte[] flac = new byte[44];
        put(flac, 0, "fLaC");
        byte[] mpeg = new byte[32];
        mpeg[2] = 1;
        mpeg[3] = (byte) 0xba;
        record Example(byte[] bytes, String mime, String extension) {}
        for (Example example : List.of(
                new Example(wav(), "audio/x-wav", "wav"),
                new Example(webm, "audio/webm;codecs=opus", "webm"),
                new Example(mp4, "video/mp4", "mp4"),
                new Example(mp4, "audio/x-m4a", "mp4"),
                new Example(mp3, "audio/mpeg", "mp3"),
                new Example(ogg, "audio/ogg", "ogg"),
                new Example(flac, "audio/flac", "flac"),
                new Example(mpeg, "video/mpeg", "mpeg"))) {
            var file = new MockMultipartFile("file", "private-path", example.mime(), example.bytes());
            DraftAudio.Input audio = DraftAudio.read(file);
            assertThat(audio.filename()).isEqualTo("voice-note." + example.extension());
            assertThat(audio.bytes()).containsExactly(example.bytes());
        }
        assertThat(DraftAudio.read(new MockMultipartFile("file", "blob", "application/octet-stream", wav())).filename())
                .isEqualTo("voice-note.wav");
    }

    @Test
    void rejectsForgedOrMismatchedTypesAndEmptyInput() {
        for (MockMultipartFile file : List.of(
                new MockMultipartFile("file", "fake.webm", "audio/webm", wav()),
                new MockMultipartFile("file", "page.wav", "audio/wav", "<html>not audio</html>".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("file", "voice.wav", "text/html", wav()),
                new MockMultipartFile("file", "voice.wav", "not a mime type", wav()),
                new MockMultipartFile("file", "truncated.wav", "audio/wav", Arrays.copyOf(wav(), 12)))) {
            assertThatThrownBy(() -> DraftAudio.read(file)).isInstanceOfSatisfying(RootException.class,
                    error -> assertThat(error.getStatus()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE));
        }
        assertThatThrownBy(() -> DraftAudio.read(new MockMultipartFile("file", new byte[0])))
                .isInstanceOfSatisfying(RootException.class,
                        error -> assertThat(error.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void rejectsDeclaredOversizeBeforeReading() throws Exception {
        MultipartFile file = mock(MultipartFile.class);
        when(file.getSize()).thenReturn((long) DraftAudio.MAX_BYTES + 1);
        assertThatThrownBy(() -> DraftAudio.read(file)).isInstanceOfSatisfying(RootException.class,
                error -> assertThat(error.getStatus()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE));
        verify(file, never()).getInputStream();
    }

    @Test
    void limitsActualBytesEvenWhenReportedSizeIsWrongAndClosesStream() throws Exception {
        byte[] bytes = new byte[DraftAudio.MAX_BYTES + 2];
        MultipartFile file = mock(MultipartFile.class);
        when(file.getSize()).thenReturn(1L);
        ByteArrayInputStream stream = spy(new ByteArrayInputStream(bytes));
        when(file.getInputStream()).thenReturn(stream);
        assertThatThrownBy(() -> DraftAudio.read(file)).isInstanceOfSatisfying(RootException.class,
                error -> assertThat(error.getStatus()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE));
        verify(stream).readNBytes(DraftAudio.MAX_BYTES + 1);
        verify(stream).close();
    }

    @Test
    void unreadableUploadReturnsHelpfulErrorWithoutExposingFilesystemMessage() throws Exception {
        MultipartFile file = mock(MultipartFile.class);
        when(file.getInputStream()).thenThrow(new IOException("private filesystem path"));
        assertThatThrownBy(() -> DraftAudio.read(file)).isInstanceOfSatisfying(RootException.class, error -> {
            assertThat(error.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(error.getMessage()).doesNotContain("private filesystem path");
            assertThat(error.getCause()).isNull();
        });
    }
}
