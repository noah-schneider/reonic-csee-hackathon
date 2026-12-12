package de.pitpath.sitevisit.services;

import java.util.Locale;
import java.util.regex.Pattern;

/** Only the operator's transcript enters this short, per-call command buffer. */
final class VoiceCommands {
    enum Action { END, CHECKLIST, NONE }

    private static final String REQUEST = "(?:(?:ok|okay|hey|reonic|thanks|thank you|please|can you|could you|would you|now|bitte|kannst du|jetzt|danke) )*";
    private static final String SUFFIX = "(?: (?:please|now|thanks|thank you|for me|bitte|jetzt|danke))*";
    private static final Pattern END = Pattern.compile(REQUEST +
            "(?:hang ?up(?: (?:the |this )?(?:phone|call))?|(?:end|stop|close|finish) (?:the |this |our )?(?:voice )?(?:call|conversation|session|chat)|stop|disconnect|auflegen|leg(?:e)? (?:bitte )?auf|(?:den |das )?(?:anruf|gespräch|telefonat) beenden)" + SUFFIX);
    private static final Pattern CHECKLIST = Pattern.compile(REQUEST +
            "(?:(?:open|show|bring up|pull up)(?: me)? (?:the |my |this )?check ?list|(?:öffne|zeige?|öffnen) (?:mir )?(?:die |meine )?checkliste|checkliste öffnen)" + SUFFIX);

    private final StringBuilder input = new StringBuilder();
    private long lastEnd;

    Action append(String fragment, long start, long end) {
        // Live emits timed text fragments, sometimes splitting a single word across events.
        if (start - lastEnd > 1100) input.setLength(0);
        lastEnd = end;
        input.append(fragment);
        if (input.length() > 320) input.delete(0, input.length() - 320);
        String phrase = input.toString().strip().toLowerCase(Locale.ROOT)
                .replaceFirst("(?s)^.*[.!?]\\s+(?=\\p{L})", "")
                .replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
        if (END.matcher(phrase).matches()) return Action.END;
        if (CHECKLIST.matcher(phrase).matches()) return Action.CHECKLIST;
        return Action.NONE;
    }
}
