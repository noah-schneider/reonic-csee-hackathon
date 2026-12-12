package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.web.multipart.MultipartFile;

public final class DocumentText {
    private DocumentText() {}

    public static String read(MultipartFile file) throws IOException {
        if (file.getSize() > 15 * 1024 * 1024) throw new BadRequestException("Choose a document under 15 MB");
        byte[] bytes = file.getBytes();
        String name = file.getOriginalFilename();
        String text;
        if ("application/pdf".equals(file.getContentType())
                || name != null && name.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            try (var pdf = Loader.loadPDF(bytes)) {
                if (pdf.getNumberOfPages() > 100) throw new BadRequestException("Choose up to 100 PDF pages");
                text = new PDFTextStripper().getText(pdf);
                if (text.isBlank()) throw new BadRequestException("This PDF has no readable text. Upload a searchable PDF.");
            } catch (IOException e) {
                throw new BadRequestException("Choose a readable, unlocked PDF");
            }
        } else {
            try {
                text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            } catch (java.nio.charset.CharacterCodingException e) {
                throw new BadRequestException("Choose a UTF-8 text file or searchable PDF");
            }
        }
        if (text.indexOf(0) >= 0) throw new BadRequestException("Choose a text document");
        if (text.length() > 100_000) throw new BadRequestException("Choose a document under 100,000 characters");
        return text;
    }
}
