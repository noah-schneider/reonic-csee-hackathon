package de.pitpath.sitevisit.services;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The salutation of every message to the customer. Messages address the customer formally ("Sie"), so the
 * greeting does too: "Guten Tag Frau Schneider" when the visit's customer name carries Frau or Herr, otherwise
 * just "Guten Tag". A first name is never used, and a gender is never guessed from a name.
 */
public final class CustomerGreeting {

    private CustomerGreeting() {}

    /** Without punctuation, e.g. "Guten Tag Herr Dr. Weiß", "Guten Tag Familie Müller", "Hello Ms Schneider". */
    public static String of(String customerName, boolean de) {
        String hello = de ? "Guten Tag" : "Hello";
        String salutation = salutation(customerName, de);
        return salutation == null ? hello : hello + " " + salutation;
    }

    /** "Frau Schneider", "Herr Dr. Weiß", "Familie Müller", or null when the name does not say how to address them. */
    static String salutation(String customerName, boolean de) {
        if (customerName == null || customerName.isBlank()) return null;
        String[] parts = customerName.strip().split("\\s+");
        if (parts.length < 2) return null;
        String title = switch (key(parts[0])) {
            case "frau", "mrs", "ms" -> de ? "Frau" : "Ms";
            case "herr", "mr" -> de ? "Herr" : "Mr";
            case "familie", "family" -> de ? "Familie" : null;
            default -> null;
        };
        if (title == null) return null;
        List<String> words = new ArrayList<>(List.of(title));
        int i = 1;
        while (i < parts.length - 1 && academic(parts[i])) words.add(parts[i++]);
        String last = parts[parts.length - 1];
        if (academic(last)) return null;
        words.add(last);
        return String.join(" ", words);
    }

    private static boolean academic(String word) {
        String k = key(word);
        return k.equals("dr") || k.equals("prof") || k.equals("dipl");
    }

    private static String key(String word) {
        return word.toLowerCase(Locale.ROOT).replaceAll("[.,]", "");
    }
}
