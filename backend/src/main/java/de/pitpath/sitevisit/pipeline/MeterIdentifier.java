package de.pitpath.sitevisit.pipeline;

import java.util.regex.Pattern;

/** Match the subject in a longer OCR label or claim topic without treating a cabinet as a meter. */
public final class MeterIdentifier {
    private static final Pattern FIELD = Pattern.compile(
            "(?iu)\\b(?:meter[ -]+(?:number|serial|identifier|id|no)|(?:zähler|zaehler|zahler|mess)[ -]?(?:nummer|nr))\\b");

    private MeterIdentifier() {}

    public static boolean isField(String label) {
        return label != null && !CabinetIdentifier.isCabinetField(label)
                && FIELD.matcher(label.replace('_', ' ')).find();
    }
}
