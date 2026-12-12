package de.pitpath.sitevisit.eval;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Only convert an explicit scalar and compatible unit. Keep identifiers, registers and bare numbers literal. */
final class MeasurementTokens {
    private MeasurementTokens() {}

    private record Scale(String dimension, int exponent) {}

    private static final Map<String, Scale> UNITS = Map.ofEntries(
            Map.entry("mm", new Scale("length", -3)), Map.entry("cm", new Scale("length", -2)),
            Map.entry("m", new Scale("length", 0)), Map.entry("km", new Scale("length", 3)),
            Map.entry("m2", new Scale("area", 0)), Map.entry("cm2", new Scale("area", -4)),
            Map.entry("m3", new Scale("volume", 3)), Map.entry("l", new Scale("volume", 0)),
            Map.entry("ml", new Scale("volume", -3)), Map.entry("w", new Scale("power", 0)),
            Map.entry("kw", new Scale("power", 3)), Map.entry("kwp", new Scale("peak", 3)),
            Map.entry("wp", new Scale("peak", 0)), Map.entry("wh", new Scale("energy", 0)),
            Map.entry("kwh", new Scale("energy", 3)), Map.entry("g", new Scale("mass", -3)),
            Map.entry("kg", new Scale("mass", 0)));
    private static final Pattern TOKENS = Pattern.compile(
            "(?iu)(?<![\\p{L}\\d])(?<!\\d[.,])([+\\-−]?\\d+(?:[.,]\\d+)?)\\h*("
                    + String.join("|", UNITS.keySet()) + ")(?![\\p{L}\\d/])"
                    + "|[\\p{L}\\d]*\\d[\\p{L}\\d]*(?:[.,]\\d+)*");

    static boolean preserves(String reference, String answer) {
        List<String> remaining = tokens(answer);
        for (String token : tokens(reference)) if (!remaining.remove(token)) return false;
        return true;
    }

    private static List<String> tokens(String text) {
        var matcher = TOKENS.matcher(text.toLowerCase(Locale.ROOT).replace('²', '2').replace('³', '3'));
        var tokens = new ArrayList<String>();
        while (matcher.find()) {
            if (matcher.group(1) == null) {
                tokens.add(matcher.group());
            } else {
                String literal = matcher.group(1);
                // A comma followed by three digits can denote either a thousands or decimal separator.
                if (literal.matches("[+-]?[1-9]\\d*,\\d{3}")) {
                    tokens.add(matcher.group().replaceAll("\\h", ""));
                    continue;
                }
                var scale = UNITS.get(matcher.group(2));
                var number = new BigDecimal(literal.replace(',', '.').replace('−', '-'));
                tokens.add(scale.dimension() + "=" + number.scaleByPowerOfTen(scale.exponent())
                        .stripTrailingZeros().toPlainString());
            }
        }
        return tokens;
    }
}
