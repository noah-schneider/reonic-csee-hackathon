package de.pitpath.sitevisit.handover;

import de.pitpath.sitevisit.handover.HandoverModels.*;
import java.text.NumberFormat;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * Renders the handover as well-formed XHTML. The shared link and the PDF use the same markup; the PDF variant
 * embeds its images and leaves out the browser actions. CSS stays within what openhtmltopdf supports (no flexbox).
 */
public final class HandoverHtml {

    /** How the page is delivered. Images are URLs on the web and data URIs in the PDF. */
    public record Mode(boolean pdf, String pdfUrl, String fontBase, String logoSrc,
                       Function<KeyPhoto, String> photoSrc, Function<FloorPlan, String> floorPlanSrc) {}

    private static final ZoneId ZONE = ZoneId.of("Europe/Berlin");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH);

    private HandoverHtml() {}

    public static String render(Handover h, Mode mode) {
        StringBuilder out = new StringBuilder(32_000);
        Header head = h.header();
        String customer = blank(head.customerName()) ? head.title() : head.customerName();
        out.append("<!DOCTYPE html>\n<html lang=\"en\" xmlns=\"http://www.w3.org/1999/xhtml\"><head>")
                .append("<meta charset=\"utf-8\"/>")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"/>")
                .append("<meta name=\"robots\" content=\"noindex, nofollow\"/>")
                .append("<meta name=\"referrer\" content=\"no-referrer\"/>")
                .append("<title>").append(esc("Handover · " + customer)).append("</title>")
                .append("<style>").append(css(mode, customer)).append("</style></head>")
                .append("<body class=\"").append(mode.pdf() ? "pdf" : "web").append("\"><div class=\"doc\">");

        topBar(out, h, mode);
        hero(out, head);
        risks(out, h.risks());
        facts(out, h.facts());
        access(out, h.access());
        promises(out, h.promises());
        openPoints(out, h.openPoints());
        photos(out, h.photos(), mode);
        floorPlans(out, h.floorPlans(), mode);
        offers(out, h.offers());
        funding(out, h.funding());
        paperwork(out, h.paperwork(), mode);

        out.append("<p class=\"footnote\">")
                .append("<span class=\"rep\">Reported by customer</span> marks values only said in the conversation, with no photo evidence. ")
                .append("Prepared by the Reonic site visit copilot from the visit checklist, photos and conversation. ")
                .append("Nothing here has been sent to the customer, the grid operator or KfW.</p>");
        out.append("</div></body></html>");
        return out.toString();
    }

    private static void topBar(StringBuilder out, Handover h, Mode mode) {
        out.append("<table class=\"topbar\"><tr><td class=\"brand\"><img class=\"logo\" alt=\"Reonic\" src=\"")
                .append(esc(mode.logoSrc())).append("\"/></td><td class=\"meta\">")
                .append("<div class=\"eyebrow\">Planner handover</div>")
                .append("<div class=\"muted small\">Updated ").append(esc(STAMP.format(h.generatedAt().atZone(ZONE))))
                .append("</div>");
        if (!mode.pdf()) {
            out.append("<div class=\"actions\"><a class=\"btn primary\" href=\"").append(esc(mode.pdfUrl()))
                    .append("\">Download PDF</a></div>");
        }
        out.append("</td></tr></table>");
    }

    private static void hero(StringBuilder out, Header head) {
        out.append("<div class=\"hero\"><h1>").append(esc(blank(head.customerName()) ? head.title() : head.customerName()))
                .append("</h1>");
        if (!blank(head.address())) out.append("<div class=\"lead\">").append(esc(head.address())).append("</div>");
        StringBuilder when = new StringBuilder();
        if (head.visitDate() != null) when.append("Site visit ").append(DATE.format(head.visitDate()));
        if (!blank(head.start())) {
            when.append(when.isEmpty() ? "" : ", ").append(head.start());
            if (!blank(head.end())) when.append("–").append(head.end());
        }
        if (!blank(head.consultant())) when.append(when.isEmpty() ? "" : " · ").append(head.consultant());
        if (!when.isEmpty()) out.append("<div class=\"muted\">").append(esc(when.toString())).append("</div>");
        out.append("<div class=\"pills\">");
        if (head.pv()) out.append("<span class=\"pill info\">PV</span> ");
        if (head.heatPump()) out.append("<span class=\"pill info\">Heat pump</span> ");
        int pct = head.completionPercent();
        String tone = pct >= 75 ? "ok" : pct >= 40 ? "warn" : "err";
        out.append("<span class=\"pill ").append(tone).append("\">Checklist ").append(pct).append("% complete</span>");
        out.append("</div></div>");
    }

    private static void risks(StringBuilder out, List<Risk> risks) {
        section(out, "Risks and conflicts", risks.isEmpty() ? "No flags or conflicts." : null);
        if (risks.isEmpty()) return;
        out.append("<table class=\"list\">");
        for (Risk r : risks) {
            String[] pill = switch (r.kind()) {
                case "conflict" -> new String[]{"warn", "Conflict"};
                case "check" -> new String[]{"info", "Check"};
                case "hazard" -> new String[]{"warn", "Hazard"};
                default -> switch (r.level()) {
                    case "high" -> new String[]{"err", "High"};
                    case "low" -> new String[]{"neutral", "Note"};
                    default -> new String[]{"warn", "Medium"};
                };
            };
            out.append("<tr class=\"keep\"><td class=\"tag\"><span class=\"pill ").append(pill[0]).append("\">")
                    .append(pill[1]).append("</span></td><td><div class=\"strong\">").append(esc(r.title())).append("</div>");
            if (!blank(r.detail())) out.append("<div class=\"muted\">").append(esc(r.detail())).append("</div>");
            out.append("</td></tr>");
        }
        out.append("</table>");
    }

    private static void facts(StringBuilder out, List<FactGroup> groups) {
        if (groups.isEmpty()) return;
        section(out, "Key facts", null);
        // Two columns of groups, balanced by row count.
        int total = groups.stream().mapToInt(g -> g.facts().size() + 1).sum();
        int left = 0;
        int split = 0;
        while (split < groups.size() && left + groups.get(split).facts().size() + 1 <= (total + 1) / 2) {
            left += groups.get(split).facts().size() + 1;
            split++;
        }
        if (split == 0) split = 1;
        out.append("<table class=\"cols\"><tr><td class=\"col\">");
        for (int i = 0; i < groups.size(); i++) {
            if (i == split) out.append("</td><td class=\"col\">");
            FactGroup g = groups.get(i);
            out.append("<table class=\"facts keep\"><tr><th colspan=\"2\">").append(esc(g.title())).append("</th></tr>");
            for (Fact f : g.facts()) factRow(out, f.label(), f.value(), f.origin(), f.evidence());
            out.append("</table>");
        }
        out.append("</td></tr></table>");
    }

    private static void factRow(StringBuilder out, String label, String value, Origin origin, String evidence) {
        out.append("<tr><td class=\"label\">").append(esc(label)).append("</td><td class=\"value\">").append(esc(value));
        if (origin == Origin.CUSTOMER) out.append(" <span class=\"rep\">reported by customer</span>");
        else if (origin == Origin.PHOTO && evidence != null) {
            out.append(" <span class=\"src\">Photo ").append(esc(evidence)).append("</span>");
        }
        out.append("</td></tr>");
    }

    private static void access(StringBuilder out, List<Fact> access) {
        if (access.isEmpty()) return;
        section(out, "Access and site notes", null);
        out.append("<table class=\"facts wide\">");
        for (Fact f : access) factRow(out, f.label(), f.value(), f.origin(), f.evidence());
        out.append("</table>");
    }

    private static void promises(StringBuilder out, List<Promise> promises) {
        if (promises.isEmpty()) return;
        section(out, "Promises and agreements", null);
        out.append("<table class=\"list\">");
        for (Promise p : promises) {
            out.append("<tr class=\"keep\"><td class=\"tag\"><span class=\"pill ")
                    .append(p.by() == Owner.CUSTOMER ? "neutral\">Customer" : "info\">Consultant")
                    .append("</span></td><td><span class=\"quote\">“").append(esc(p.text())).append("”</span>");
            if (p.timeSeconds() != null) out.append(" <span class=\"src\">").append(clock(p.timeSeconds())).append("</span>");
            out.append("</td></tr>");
        }
        out.append("</table>");
    }

    private static void openPoints(StringBuilder out, List<OpenPoint> points) {
        section(out, "Open points", points.isEmpty() ? "Nothing open. Ready for planning." : null);
        if (points.isEmpty()) return;
        out.append("<table class=\"grid\"><tr><th>Point</th><th class=\"who\">Who delivers</th><th class=\"how\">Next step</th></tr>");
        for (OpenPoint p : points) {
            out.append("<tr class=\"keep\"><td class=\"strong\">").append(esc(p.title())).append("</td><td class=\"who\">")
                    .append(owner(p.owner())).append("</td><td class=\"how muted\">").append(esc(p.action())).append("</td></tr>");
        }
        out.append("</table>");
    }

    private static void photos(StringBuilder out, List<KeyPhoto> photos, Mode mode) {
        if (photos.isEmpty()) return;
        section(out, "Key photos", null);
        out.append("<table class=\"photos\">");
        for (int i = 0; i < photos.size(); i += 3) {
            out.append("<tr class=\"keep\">");
            for (int j = i; j < i + 3; j++) {
                out.append("<td class=\"photo\">");
                if (j < photos.size()) {
                    KeyPhoto p = photos.get(j);
                    out.append("<img alt=\"").append(esc(p.caption())).append("\" src=\"").append(esc(mode.photoSrc().apply(p)))
                            .append("\"/><div class=\"small\"><span class=\"strong\">").append(esc(p.caption()))
                            .append("</span> <span class=\"src\">").append(esc(p.filename())).append("</span></div>");
                }
                out.append("</td>");
            }
            out.append("</tr>");
        }
        out.append("</table>");
    }

    private static void floorPlans(StringBuilder out, List<FloorPlan> plans, Mode mode) {
        List<FloorPlan> shown = plans == null ? List.of()
                : plans.stream().filter(p -> p.image() != null && p.image().length > 0).toList();
        if (shown.isEmpty()) return;
        section(out, shown.size() == 1 ? "Floor plan" : "Floor plans", null);
        for (FloorPlan plan : shown) {
            out.append("<div class=\"keep floorplan\"><img alt=\"Floor plan\" src=\"")
                    .append(esc(mode.floorPlanSrc().apply(plan))).append("\"/>");
            if (!blank(plan.caption())) out.append("<div class=\"muted small\">").append(esc(plan.caption())).append("</div>");
            out.append("</div>");
        }
    }

    private static void offers(StringBuilder out, List<OfferInterest> offers) {
        if (offers == null || offers.isEmpty()) return;
        section(out, "Offers the customer is interested in", null);
        out.append("<table class=\"grid\"><tr><th>Offer</th><th class=\"price\">Rough range</th></tr>");
        int low = 0;
        int high = 0;
        int monthlyLow = 0;
        int monthlyHigh = 0;
        boolean oneOff = false;
        boolean monthly = false;
        for (OfferInterest o : offers) {
            out.append("<tr class=\"keep\"><td><div class=\"strong\">").append(esc(o.name())).append("</div>");
            if (!blank(o.note())) out.append("<div class=\"muted\">").append(esc(o.note())).append("</div>");
            out.append("</td><td class=\"price\">").append(unbroken(priceParts(o))).append("</td></tr>");
            if (o.fromEur() != null || o.toEur() != null) {
                oneOff = true;
                low += o.fromEur() == null ? 0 : o.fromEur();
                high += o.toEur() == null ? (o.fromEur() == null ? 0 : o.fromEur()) : o.toEur();
            }
            if (o.monthlyFromEur() != null || o.monthlyToEur() != null) {
                monthly = true;
                monthlyLow += o.monthlyFromEur() == null ? 0 : o.monthlyFromEur();
                monthlyHigh += o.monthlyToEur() == null ? (o.monthlyFromEur() == null ? 0 : o.monthlyFromEur()) : o.monthlyToEur();
            }
        }
        if (oneOff || monthly) {
            List<String> parts = new ArrayList<>();
            if (oneOff) parts.add(range(low, high));
            if (monthly) parts.add((oneOff ? "+ " : "") + range(monthlyLow, monthlyHigh) + " per month");
            out.append("<tr class=\"keep total\"><td><div class=\"strong\">Rough total</div>")
                    .append("<div class=\"muted\">Placeholder guide prices, not a quote</div></td><td class=\"price strong\">")
                    .append(unbroken(parts)).append("</td></tr>");
        }
        out.append("</table>");
    }

    /** One-off range, monthly fee, or both. */
    static String price(OfferInterest o) {
        return String.join(" ", priceParts(o));
    }

    private static List<String> priceParts(OfferInterest o) {
        boolean oneOff = o.fromEur() != null || o.toEur() != null;
        boolean monthly = o.monthlyFromEur() != null || o.monthlyToEur() != null;
        if (!oneOff && !monthly) return List.of("On request");
        List<String> parts = new ArrayList<>();
        if (oneOff) parts.add(range(o.fromEur(), o.toEur()));
        if (monthly) parts.add((oneOff ? "+ " : "") + range(o.monthlyFromEur(), o.monthlyToEur()) + " per month");
        return parts;
    }

    /** Each part stays on one line; a narrow column breaks only between the one-off range and the monthly fee. */
    private static String unbroken(List<String> parts) {
        return parts.stream().map(p -> "<span class=\"nw\">" + esc(p) + "</span>")
                .collect(java.util.stream.Collectors.joining(" "));
    }

    private static void funding(StringBuilder out, FundingTotal funding) {
        if (funding == null || funding.totalEur() == null) return;
        section(out, "Funding", null);
        out.append("<div class=\"callout\"><span class=\"muted\">")
                .append(esc(blank(funding.label()) ? "Expected funding total" : funding.label()))
                .append("</span> <span class=\"big\">").append(esc(eur(funding.totalEur()))).append("</span></div>");
    }

    private static void paperwork(StringBuilder out, Paperwork paperwork, Mode mode) {
        if (paperwork == null || paperwork.blocks().isEmpty()) return;
        out.append("<div class=\"paperwork\">");
        section(out, "Paperwork", null);
        out.append("<p class=\"muted small\">").append(esc(paperwork.note())).append("</p>");
        for (PaperworkBlock block : paperwork.blocks()) {
            long missing = block.missing();
            out.append("<div class=\"block\"><table class=\"blockhead keep\"><tr><td><h3>").append(esc(block.title()))
                    .append("</h3><div class=\"muted\">").append(esc(block.summary())).append("</div></td><td class=\"count\">")
                    .append(missing == 0 ? "<span class=\"pill ok\">Complete</span>"
                            : "<span class=\"pill err\">" + missing + " missing</span>")
                    .append("</td></tr></table>");
            for (PaperworkGroup group : block.groups()) {
                out.append("<table class=\"grid paper\"><tr><th>").append(esc(group.title()))
                        .append("</th><th class=\"pv\"></th><th class=\"status\"></th></tr>");
                for (PaperworkEntry e : group.entries()) {
                    out.append("<tr class=\"keep\"><td><div class=\"strong\">").append(esc(e.label())).append("</div>");
                    if (!blank(e.detail())) out.append("<div class=\"muted small\">").append(esc(e.detail())).append("</div>");
                    out.append("</td><td class=\"pv\">");
                    if (!blank(e.value())) {
                        out.append(esc(e.value()));
                        if (e.reportedByCustomer()) out.append(" <span class=\"rep\">reported by customer</span>");
                    }
                    out.append("</td><td class=\"status\">").append(status(e.status())).append("</td></tr>");
                }
                out.append("</table>");
            }
            if (!block.sources().isEmpty()) {
                out.append("<div class=\"sources small muted\">Sources: ");
                for (int i = 0; i < block.sources().size(); i++) {
                    Link link = block.sources().get(i);
                    if (i > 0) out.append(" · ");
                    out.append("<a href=\"").append(esc(link.url())).append("\">").append(esc(link.label())).append("</a>");
                }
                out.append("</div>");
            }
            out.append("</div>");
        }
        if (!mode.pdf() && !blank(paperwork.customerMessage())) {
            out.append("<div class=\"block\"><h3>Document list for the customer</h3>")
                    .append("<div class=\"muted small\">Draft only. Copy it from the app to send it.</div>")
                    .append("<div class=\"message\">").append(esc(paperwork.customerMessage())).append("</div></div>");
        }
        out.append("</div>");
    }

    private static String status(EntryStatus status) {
        return switch (status) {
            case DONE -> "<span class=\"pill ok\">Done</span>";
            case CHECK -> "<span class=\"pill warn\">Check</span>";
            case MISSING -> "<span class=\"pill err\">Missing</span>";
        };
    }

    private static void section(StringBuilder out, String title, String empty) {
        out.append("<h2>").append(esc(title)).append("</h2>");
        if (empty != null) out.append("<p class=\"muted\">").append(esc(empty)).append("</p>");
    }

    static String owner(Owner owner) {
        return switch (owner) {
            case CUSTOMER -> "Customer";
            case CONSULTANT -> "Consultant";
            case PLANNER -> "Planner";
            case INSTALLER -> "Installer";
        };
    }

    static String eur(int value) {
        NumberFormat format = NumberFormat.getIntegerInstance(Locale.GERMANY);
        return format.format(value) + " €";
    }

    static String range(Integer from, Integer to) {
        if (from == null && to == null) return "On request";
        if (from == null) return "up to " + eur(to);
        if (to == null || to.equals(from)) return "from " + eur(from);
        return eur(from) + " – " + eur(to);
    }

    static String clock(double seconds) {
        long s = Math.max(0, Math.round(seconds));
        return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /** Escapes text for XHTML and drops characters XML cannot carry. */
    static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                case '\'' -> b.append("&#39;");
                default -> {
                    if (c < 0x20 && c != '\n' && c != '\t' && c != '\r') continue;
                    b.append(c);
                }
            }
        }
        return b.toString();
    }

    private static String css(Mode mode, String customer) {
        String fonts = mode.pdf() ? "" : """
                @font-face { font-family: 'Geist'; font-weight: 400; src: url('%1$s/Geist.ttf') format('truetype'); }
                @font-face { font-family: 'Geist'; font-weight: 500; src: url('%1$s/Geist-Medium.ttf') format('truetype'); }
                @font-face { font-family: 'Geist'; font-weight: 600; src: url('%1$s/Geist-SemiBold.ttf') format('truetype'); }
                """.formatted(mode.fontBase());
        String page = !mode.pdf() ? "" : """
                @page { size: A4; margin: 13mm 13mm 15mm 13mm;
                  @bottom-left { content: "Reonic · Planner handover · %s"; font-family: 'Geist'; font-size: 7pt; color: #71717a; }
                  @bottom-right { content: "Page " counter(page) " of " counter(pages); font-family: 'Geist'; font-size: 7pt; color: #71717a; }
                }
                """.formatted(customer.replace("\\", "").replace("\"", "'"));
        return fonts + page + BASE_CSS + (mode.pdf() ? PDF_CSS : WEB_CSS);
    }

    private static final String BASE_CSS = """
            html { background: #fdfdfb; }
            body { margin: 0; font-family: 'Geist', 'Helvetica Neue', Arial, sans-serif; color: #1b1d20; background: #fdfdfb; line-height: 1.4; }
            .doc { margin: 0 auto; }
            table { border-collapse: collapse; width: 100%; }
            td, th { vertical-align: top; text-align: left; padding: 0; }
            h1 { font-size: 2.2em; line-height: 1.05; font-weight: 600; letter-spacing: -0.02em; margin: 0 0 0.25em 0; }
            h2 { font-size: 1.2em; font-weight: 600; letter-spacing: -0.01em; margin: 1.5em 0 0.5em 0; padding-left: 0.6em; border-left: 2px solid #374be6; page-break-after: avoid; }
            h3 { font-size: 1.05em; font-weight: 600; margin: 0 0 0.15em 0; color: #071b71; }
            p { margin: 0.3em 0; }
            a { color: #1c71ef; text-decoration: none; }
            .muted { color: #52525b; }
            .small { font-size: 0.85em; }
            .strong { font-weight: 500; }
            .lead { font-size: 1.15em; margin-bottom: 0.2em; }
            .eyebrow { color: #374be6; font-weight: 600; font-size: 0.95em; }
            .topbar { margin-bottom: 1.4em; }
            .topbar .meta { text-align: right; vertical-align: middle; }
            .topbar .brand { vertical-align: middle; }
            .hero { padding-bottom: 0.4em; }
            .pills { margin-top: 0.7em; }
            .pill { display: inline-block; border-radius: 999px; padding: 0.1em 0.65em; font-size: 0.78em; font-weight: 600; white-space: nowrap; line-height: 1.5; }
            .ok { background: #d8f0dd; color: #166a30; }
            .warn { background: #fceec8; color: #7a5a0a; }
            .err { background: #fad8d2; color: #a81d12; }
            .info { background: #e5ebfc; color: #2350c8; }
            .neutral { background: #f4f4f5; color: #52525b; }
            .err-text { color: #a81d12; }
            .rep { color: #8a6508; font-size: 0.8em; font-weight: 500; white-space: nowrap; }
            .src { color: #71717a; font-size: 0.82em; }
            .list td { padding: 0.45em 0; border-bottom: 1px solid #e4e4e7; }
            .list td.tag { width: 7.2em; padding-right: 0.6em; }
            .quote { font-style: normal; }
            .cols td.col { width: 50%; padding-right: 1.2em; }
            .cols td.col + td.col { padding-right: 0; padding-left: 1.2em; }
            .facts { margin-bottom: 0.8em; }
            .facts th { font-size: 0.8em; font-weight: 600; color: #374be6; padding: 0 0 0.2em 0; }
            .facts td { padding: 0.32em 0; border-top: 1px solid #e4e4e7; }
            .facts td.label { width: 40%; color: #52525b; padding-right: 0.8em; }
            .facts.wide td.label { width: 22%; }
            .grid th { font-size: 0.8em; font-weight: 600; color: #52525b; padding: 0 0.6em 0.3em 0; border-bottom: 1px solid #e4e4e7; }
            .grid td { padding: 0.45em 0.6em 0.45em 0; border-bottom: 1px solid #e4e4e7; }
            .grid .who { width: 9em; }
            .grid .how { width: 11em; }
            .grid .price { width: 15em; text-align: right; padding-right: 0; }
            .nw { white-space: nowrap; }
            .grid .status { width: 5.2em; text-align: right; padding-right: 0; }
            .paper td { padding-top: 0.32em; padding-bottom: 0.32em; }
            .paper .pv { width: 36%; }
            .photos { margin-top: 0.2em; table-layout: fixed; }
            .photos td.photo { width: 33.33%; padding: 0 0.5em 0.9em 0; }
            .photos img { width: 100%; display: block; border-radius: 10px; margin-bottom: 0.35em; }
            .floorplan img { max-width: 100%; display: block; border: 1px solid #e4e4e7; border-radius: 10px; margin-bottom: 0.3em; }
            .callout { background: #f1f5fd; border-radius: 12px; padding: 0.7em 1em; }
            .callout .big { font-size: 1.3em; font-weight: 600; color: #071b71; }
            .block { border: 1px solid #e4e4e7; background: #ffffff; border-radius: 14px; padding: 0.9em 1em 0.8em 1em; margin-bottom: 0.9em; }
            .blockhead { margin-bottom: 0.5em; }
            .blockhead td.count { text-align: right; width: 7em; }
            .paper { margin-top: 0.4em; }
            .sources { margin-top: 0.6em; }
            .message { white-space: pre-wrap; background: #f4f4f5; border-radius: 10px; padding: 0.8em 1em; margin-top: 0.5em; font-size: 0.95em; }
            .footnote { margin-top: 1.6em; padding-top: 0.8em; border-top: 1px solid #e4e4e7; font-size: 0.8em; color: #71717a; }
            .keep { page-break-inside: avoid; }
            """;

    private static final String PDF_CSS = """
            html, body { background: #ffffff; }
            body { font-size: 8.4pt; }
            .logo { height: 16pt; }
            h1 { font-size: 20pt; }
            h2 { margin-top: 1.2em; }
            .topbar { margin-bottom: 1em; }
            .list td { padding: 0.35em 0; }
            .grid td { padding-top: 0.32em; padding-bottom: 0.32em; }
            .facts td { padding: 0.25em 0; }
            .photos td.photo { padding-bottom: 0.5em; }
            .floorplan img { max-height: 120mm; }
            .paperwork { page-break-before: always; }
            .paperwork h2 { margin-top: 0; }
            """;

    private static final String WEB_CSS = """
            body { font-size: 15px; }
            .doc { max-width: 920px; padding: 28px 16px 48px 16px; }
            .logo { height: 24px; }
            .actions { margin-top: 8px; }
            .btn { display: inline-block; border-radius: 999px; padding: 7px 16px; font-size: 14px; font-weight: 500; }
            .btn.primary { background: #1b1d20; color: #fdfdfb; }
            .btn.primary:hover { background: #3f3f46; }
            .photos img { aspect-ratio: 3 / 2; object-fit: cover; background: #f4f4f5; }
            @media (max-width: 640px) {
              body { font-size: 14px; }
              h1 { font-size: 26px; }
              .cols td.col, .cols td.col + td.col { display: block; width: auto; padding: 0; }
              .photos td.photo { width: 50%; }
              .grid .how { display: none; }
              .grid .price { width: auto; }
              .grid .who { width: 6.5em; }
              .list td.tag { width: 6.4em; }
              .topbar .meta .muted { display: none; }
            }
            @media print {
              .actions { display: none; }
              body, html { background: #ffffff; }
              .doc { padding: 0; }
            }
            """;
}
