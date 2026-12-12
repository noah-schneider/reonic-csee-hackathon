package de.pitpath.sitevisit.upsell;

import de.pitpath.sitevisit.upsell.UpsellResponse.Localized;
import de.pitpath.sitevisit.upsell.UpsellResponse.Offer;
import de.pitpath.sitevisit.upsell.UpsellResponse.Range;
import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;

/** The short, clearly preliminary price note a consultant can read out or send after the conversation. */
final class UpsellSummaryText {

    private UpsellSummaryText() {}

    static Localized build(List<Offer> interested, Range oneOff) {
        if (interested.isEmpty()) return null;
        return new Localized(text(interested, oneOff, "en"), text(interested, oneOff, "de"));
    }

    private static String text(List<Offer> interested, Range oneOff, String language) {
        boolean de = "de".equals(language);
        StringBuilder out = new StringBuilder(de
                ? "Grobe Preisspanne für die besprochenen Zusatzoptionen (vorläufig):\n"
                : "Rough price range for the additional options we discussed (preliminary):\n");
        for (Offer offer : interested) {
            out.append("· ").append(name(offer, de)).append(": ").append(price(offer, de)).append('\n');
        }
        if (oneOff.high() > 0) {
            out.append(de ? "Einmalig zusammen: ca. " : "One-off total: about ")
                    .append(range(oneOff, de)).append(" €\n");
        }
        out.append(de
                ? "Das sind grobe Richtpreise. Den finalen Preis bekommst du nach der Planung."
                : "These are rough guide prices. You get the final price after planning.");
        return out.toString();
    }

    private static String name(Offer offer, boolean de) {
        return de && offer.name().de() != null ? offer.name().de() : offer.name().en();
    }

    static String price(Offer offer, boolean de) {
        StringBuilder price = new StringBuilder();
        if (offer.oneOff() != null) price.append(range(offer.oneOff(), de)).append(" €");
        if (offer.monthly() != null) {
            if (!price.isEmpty()) price.append(" + ");
            price.append(range(offer.monthly(), de)).append(de ? " € pro Monat" : " € per month");
        }
        if (offer.priceSuffix() != null) {
            price.append(' ').append(de && offer.priceSuffix().de() != null ? offer.priceSuffix().de() : offer.priceSuffix().en());
        }
        return price.toString();
    }

    static String range(Range range, boolean de) {
        NumberFormat format = NumberFormat.getIntegerInstance(de ? Locale.GERMANY : Locale.UK);
        return range.low() == range.high() ? format.format(range.low())
                : format.format(range.low()) + "–" + format.format(range.high());
    }
}
