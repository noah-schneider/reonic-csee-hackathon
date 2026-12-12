package de.pitpath.sitevisit.handover;

import de.pitpath.sitevisit.handover.HandoverModels.Handover;
import de.pitpath.sitevisit.handover.HandoverModels.Header;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Ready-to-send texts for the planner. The app copies or opens them; nothing is sent automatically. */
public record HandoverShareTexts(String url, String pdfUrl, String whatsapp, String whatsappUrl, String emailSubject,
                                 String emailBody, String mailto, String customerDocuments) {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    public static HandoverShareTexts of(Handover handover, String url) {
        Header h = handover.header();
        String customer = blank(h.customerName()) ? h.title() : h.customerName();
        String pdfUrl = url + ".pdf";
        String scope = h.pv() && h.heatPump() ? "PV and heat pump" : h.heatPump() ? "Heat pump" : "PV";
        List<String> about = new ArrayList<>();
        about.add(scope);
        if (h.visitDate() != null) about.add("visit " + DATE.format(h.visitDate()));
        String counts = handover.risks().size() + (handover.risks().size() == 1 ? " risk or conflict" : " risks and conflicts")
                + " · " + handover.openPoints().size() + (handover.openPoints().size() == 1 ? " open point" : " open points");

        String title = "Handover: " + customer + (blank(h.address()) ? "" : ", " + h.address());
        String whatsapp = title + "\n" + String.join(" · ", about) + "\n" + counts
                + "\n\nSummary: " + url + "\nPDF: " + pdfUrl;
        String subject = "Handover: " + customer + (blank(h.address()) ? "" : " · " + h.address());
        String body = "Hi,\n\nhere is the handover from the site visit with " + customer
                + (blank(h.address()) ? "" : " (" + h.address() + ")")
                + (h.visitDate() == null ? "" : " on " + DATE.format(h.visitDate())) + ".\n\n"
                + counts + ".\n\nSummary: " + url + "\nPDF: " + pdfUrl
                + "\n\nThe link is read-only. It stops working when the handover is revoked in the app.\n";
        return new HandoverShareTexts(url, pdfUrl, whatsapp, "https://wa.me/?text=" + encode(whatsapp), subject, body,
                "mailto:?subject=" + encode(subject) + "&body=" + encode(body),
                handover.paperwork() == null ? null : handover.paperwork().customerMessage());
    }

    static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
