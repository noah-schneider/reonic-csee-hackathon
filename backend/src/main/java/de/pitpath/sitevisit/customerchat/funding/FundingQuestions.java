package de.pitpath.sitevisit.customerchat.funding;

import java.text.NumberFormat;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The funding block of the customer chat: fixed questions with numbered choices and a
 * deterministic parser. Replies are parsed here and only the structured result is kept.
 * Nothing in this class goes to a language model.
 */
public final class FundingQuestions {

    public enum Step { OCCUPANCY, PERMIT, UNITS, HEATING_TYPE, HEATING_AGE, HEATING_WORKING, INCOME, CHILD }

    private static final Pattern LEADING_NUMBER = Pattern.compile("^\\D{0,12}?(\\d{1,3})(?!\\d)(?![.,]\\d)");
    private static final Pattern AMOUNT = Pattern.compile("(\\d{1,3}(?:[.\\s]\\d{3})+|\\d{4,7})(?:,\\d+)?\\s*(k|tsd|tausend)?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SHORT_THOUSANDS = Pattern.compile("(\\d{2,3})\\s*(k|tsd|tausend)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMBER = Pattern.compile("\\d{1,4}");

    private FundingQuestions() {}

    /** The next question worth asking, or empty when every relevant answer is known. */
    public static Optional<Step> next(FundingAnswers a, FundingRules rules) {
        if (a.occupancy() == null) return Optional.of(Step.OCCUPANCY);
        if (a.occupancy() == Occupancy.NOT_OWNER) return Optional.empty();
        if (a.permitOlderThan5y() == null) return Optional.of(Step.PERMIT);
        if (a.permitOlderThan5y() == Answer.NO) return Optional.empty();
        if (a.housingUnits() == null) return Optional.of(Step.UNITS);
        // Bonuses only apply to owner-occupiers. Ask nothing more than the base grant needs.
        if (a.occupancy() != Occupancy.OWNER_OCCUPIER) return Optional.empty();
        if (a.heatingType() == null) return Optional.of(Step.HEATING_TYPE);
        var climate = rules.climateSpeedBonus();
        boolean byAge = climate.ageQualifyingHeatingTypes().contains(a.heatingType());
        boolean byType = climate.qualifyingHeatingTypes().contains(a.heatingType());
        if (byAge && a.heatingAgeYears() == null) return Optional.of(Step.HEATING_AGE);
        boolean ageQualifies = byAge && a.heatingAgeYears() != null && a.heatingAgeYears() >= climate.minimumAgeYears();
        if ((byType || ageQualifies) && a.heatingWorking() == null) return Optional.of(Step.HEATING_WORKING);
        if (a.incomeBand() == null) return Optional.of(Step.INCOME);
        // The child question changes the tier only between the first and last thresholds.
        if (a.childWithKindergeld() == null && a.incomeBand().upperEur() != null
                && a.incomeBand().upperEur() > 30_000) return Optional.of(Step.CHILD);
        return Optional.empty();
    }

    public static String question(Step step, boolean de) {
        return switch (step) {
            case OCCUPANCY -> de
                    ? "Gehört Ihnen das Haus und wohnen Sie selbst dort?\n1 = Ja, ich bin Eigentümer:in und wohne dort\n2 = Ja, aber ich wohne nicht selbst dort\n3 = Nein"
                    : "Do you own the house and live there yourself?\n1 = Yes, I own it and live there\n2 = I own it but don't live there\n3 = No";
            case PERMIT -> de
                    ? "Ist der Bauantrag für das Gebäude älter als 5 Jahre?\n1 = Ja\n2 = Nein\n3 = Weiß ich nicht"
                    : "Was the building permit applied for more than 5 years ago?\n1 = Yes\n2 = No\n3 = I don't know";
            case UNITS -> de
                    ? "Wie viele Wohnungen hat das Gebäude? Bitte eine Zahl, z. B. 1 für ein Einfamilienhaus."
                    : "How many homes are in the building? Please reply with a number, e.g. 1 for a single-family house.";
            case HEATING_TYPE -> de
                    ? "Womit heizen Sie aktuell?\n1 = Öl\n2 = Gas (Zentralheizung)\n3 = Gasetagenheizung\n4 = Kohle\n5 = Nachtspeicher\n6 = Holz oder Pellets\n7 = Etwas anderes"
                    : "How do you heat at the moment?\n1 = Oil\n2 = Gas (central heating)\n3 = Gas floor heating (Gasetagenheizung)\n4 = Coal\n5 = Night storage heaters\n6 = Wood or pellets\n7 = Something else";
            case HEATING_AGE -> de
                    ? "Wie alt ist die Heizung ungefähr? Das Einbaujahr oder das Alter in Jahren genügt."
                    : "Roughly how old is the heating? The year it was installed or its age in years is enough.";
            case HEATING_WORKING -> de
                    ? "Funktioniert die Heizung noch?\n1 = Ja\n2 = Nein"
                    : "Is the heating still working?\n1 = Yes\n2 = No";
            case INCOME -> de
                    ? "Wie hoch ist das zu versteuernde Jahreseinkommen Ihres Haushalts ungefähr?\n1 = bis 30.000 €\n2 = bis 40.000 €\n3 = bis 50.000 €\n4 = bis 60.000 €\n5 = mehr\n6 = Möchte ich nicht sagen"
                    : "Roughly what is your household's taxable annual income?\n1 = up to €30,000\n2 = up to €40,000\n3 = up to €50,000\n4 = up to €60,000\n5 = more\n6 = Prefer not to say";
            case CHILD -> de
                    ? "Lebt in Ihrem Haushalt ein Kind unter 18, für das Sie Kindergeld bekommen?\n1 = Ja\n2 = Nein"
                    : "Is there a child under 18 in your household for whom you receive child benefit (Kindergeld)?\n1 = Yes\n2 = No";
        };
    }

    public static String intro(boolean de) {
        return de
                ? "Jetzt noch kurz zur Förderung Ihrer Wärmepumpe (KfW 458). Es sind höchstens 8 kurze Fragen. Antworten Sie einfach mit der Zahl. Ihre Angaben nutzen wir nur für die Förderschätzung, nicht für die Planung. Mit „stopp“ können Sie jederzeit abbrechen."
                : "Now a few quick questions about funding for your heat pump (KfW 458). There are at most 8 short questions. Just reply with the number. We only use your answers for the funding estimate, not for planning. Reply \"stop\" at any time to skip.";
    }

    public static String retry(boolean de) {
        return de ? "Entschuldigung, das habe ich nicht verstanden. Bitte antworten Sie mit der Zahl vor der passenden Antwort."
                : "Sorry, I didn't catch that. Please reply with the number in front of your answer.";
    }

    public static boolean isStop(String text) {
        String t = normalize(text);
        return t.matches("(stop+|stopp|abbrechen|cancel|keine weiteren fragen|no more questions)[.!]*");
    }

    /** Applies a reply to the current step. Empty when the reply cannot be read. */
    public static Optional<FundingAnswers> apply(Step step, String reply, FundingAnswers a, LocalDate today) {
        String t = normalize(reply);
        if (t.isEmpty()) return Optional.empty();
        return switch (step) {
            case OCCUPANCY -> choice(t, 3).map(n -> a.withOccupancy(switch (n) {
                case 1 -> Occupancy.OWNER_OCCUPIER;
                case 2 -> Occupancy.OWNER_NOT_OCCUPIER;
                default -> Occupancy.NOT_OWNER;
            })).or(() -> yesNo(t).map(y -> a.withOccupancy(y == Answer.YES ? Occupancy.OWNER_OCCUPIER : Occupancy.NOT_OWNER)));
            case PERMIT -> choice(t, 3).map(n -> a.withPermit(n == 1 ? Answer.YES : n == 2 ? Answer.NO : Answer.UNKNOWN))
                    .or(() -> unknown(t) ? Optional.of(a.withPermit(Answer.UNKNOWN)) : yesNo(t).map(a::withPermit));
            case UNITS -> units(t).map(a::withUnits);
            case HEATING_TYPE -> choice(t, 7).map(n -> HeatingType.values()[new int[]{0, 0, 1, 2, 3, 4, 5, 6}[n]])
                    .or(() -> heatingKeyword(t)).map(a::withHeatingType);
            case HEATING_AGE -> unknown(t) ? Optional.of(a.withHeatingAge(FundingAnswers.UNKNOWN_AGE)) : age(t, today).map(a::withHeatingAge);
            case HEATING_WORKING -> choice(t, 2).map(n -> n == 1 ? Answer.YES : Answer.NO).or(() -> yesNo(t)).map(a::withHeatingWorking);
            case INCOME -> income(t).map(a::withIncome);
            case CHILD -> choice(t, 2).map(n -> n == 1 ? Answer.YES : Answer.NO).or(() -> yesNo(t)).map(a::withChild);
        };
    }

    private static String normalize(String text) {
        return text == null ? "" : text.strip().toLowerCase(Locale.ROOT).replace('’', '\'');
    }

    private static Optional<Integer> choice(String t, int max) {
        Matcher m = LEADING_NUMBER.matcher(t);
        if (!m.find()) return Optional.empty();
        int n = Integer.parseInt(m.group(1));
        return n >= 1 && n <= max ? Optional.of(n) : Optional.empty();
    }

    private static boolean unknown(String t) {
        return t.matches(".*(weiß (ich )?nicht|weiss (ich )?nicht|keine ahnung|unbekannt|don't know|dont know|not sure|no idea).*");
    }

    private static Optional<Answer> yesNo(String t) {
        if (t.matches("^(ja|jap|jo|yes|yep|yeah|klar|genau|stimmt|richtig)\\b.*")) return Optional.of(Answer.YES);
        if (t.matches("^(nein|ne|nö|no|nope|leider nicht|nicht)\\b.*")) return Optional.of(Answer.NO);
        return Optional.empty();
    }

    private static Optional<Integer> units(String t) {
        if (t.matches(".*(einfamilienhaus|single.family|detached|nur eine|only one|eine wohnung|one home).*")) return Optional.of(1);
        if (t.matches(".*(zweifamilienhaus|two.family).*")) return Optional.of(2);
        Matcher m = NUMBER.matcher(t);
        if (!m.find()) return Optional.empty();
        int n = Integer.parseInt(m.group());
        return n >= 1 && n <= 500 ? Optional.of(n) : Optional.empty();
    }

    private static Optional<HeatingType> heatingKeyword(String t) {
        if (t.matches(".*(gasetage|etagenheizung|gas floor|gas-floor).*")) return Optional.of(HeatingType.GAS_FLOOR);
        if (t.matches(".*(nachtspeicher|night storage|storage heater).*")) return Optional.of(HeatingType.NIGHT_STORAGE);
        if (t.matches("(?s)(.*[^a-zäöüß])?(öl|oel|heizöl|heizoel|oil).*")) return Optional.of(HeatingType.OIL);
        if (t.matches(".*\\b(kohle|coal)\\b.*")) return Optional.of(HeatingType.COAL);
        if (t.matches(".*(pellet|holz|wood|biomass|hackschnitzel).*")) return Optional.of(HeatingType.BIOMASS);
        if (t.matches(".*\\b(gas|erdgas|gastherme)\\b.*")) return Optional.of(HeatingType.GAS);
        if (t.matches(".*(andere|anderes|sonstig|other|something else|fernwärme|district).*")) return Optional.of(HeatingType.OTHER);
        return Optional.empty();
    }

    private static Optional<Integer> age(String t, LocalDate today) {
        Matcher m = NUMBER.matcher(t);
        if (!m.find()) return Optional.empty();
        int n = Integer.parseInt(m.group());
        if (n >= 1900 && n <= today.getYear()) return Optional.of(today.getYear() - n);
        return n <= 150 ? Optional.of(n) : Optional.empty();
    }

    private static Optional<IncomeBand> income(String t) {
        if (t.matches(".*(nicht sagen|keine angabe|möchte ich nicht|prefer not|rather not|no comment).*")) {
            return Optional.of(IncomeBand.NOT_DISCLOSED);
        }
        // A written amount is mapped to its band right here and never kept.
        Matcher k = SHORT_THOUSANDS.matcher(t);
        if (k.find()) return Optional.of(IncomeBand.forAmount(Long.parseLong(k.group(1)) * 1000));
        Matcher m = AMOUNT.matcher(t);
        if (m.find()) {
            long amount = Long.parseLong(m.group(1).replaceAll("[.\\s]", ""));
            if (amount >= 1000) return Optional.of(IncomeBand.forAmount(amount));
        }
        if (t.matches("^\\D{0,12}?(mehr|more|über|ueber|above).*")) return Optional.of(IncomeBand.ABOVE_60K);
        return choice(t, 6).map(n -> IncomeBand.values()[n - 1]);
    }

    // ------------------------------------------------------------------ estimate message

    /** The customer's estimate. Never shown to the consultant. */
    public static String estimateMessage(FundingEstimate e, boolean de, boolean alsoPv) {
        StringBuilder out = new StringBuilder();
        if (!e.eligible()) {
            out.append(de
                    ? "Nach Ihren Angaben ist eine KfW-Heizungsförderung für dieses Gebäude leider voraussichtlich nicht möglich. Ihr Berater bespricht das gern mit Ihnen."
                    : "Based on your answers, a KfW heating grant is unfortunately not expected for this building. Your advisor will be happy to talk it through with you.");
        } else {
            out.append(de
                    ? "Ihre Förderung: ca. " + euro(e.amountEur(), true) + " (" + e.percent() + " %). Unverbindliche Schätzung, verbindlich ist nur die Zusage der KfW."
                    : "Your grant: approx. " + euro(e.amountEur(), false) + " (" + e.percent() + "%). Non-binding estimate; only the KfW approval is binding.");
            out.append("\n");
            if (e.costAssumed()) {
                out.append(de
                        ? "Annahme: Wärmepumpe inkl. Einbau ca. " + euro(e.costEur(), true) + ", davon förderfähig " + euro(e.eligibleCostEur(), true) + ". Mit Ihrem Angebot rechnen wir genau nach."
                        : "Assumption: heat pump incl. installation approx. " + euro(e.costEur(), false) + ", of which " + euro(e.eligibleCostEur(), false) + " is eligible. We'll recalculate with your quote.");
            } else {
                out.append(de
                        ? "Grundlage: geplante Kosten " + euro(e.costEur(), true) + ", davon förderfähig " + euro(e.eligibleCostEur(), true) + "."
                        : "Based on planned costs of " + euro(e.costEur(), false) + ", of which " + euro(e.eligibleCostEur(), false) + " is eligible.");
            }
            if (e.permitUnconfirmed()) {
                out.append(de ? "\nVoraussetzung: Der Bauantrag für das Gebäude ist älter als 5 Jahre."
                        : "\nCondition: the building permit was applied for more than 5 years ago.");
            }
        }
        if (alsoPv) out.append("\n").append(pvNote(de));
        return out.toString();
    }

    public static String pvNote(boolean de) {
        return de ? "Für PV gibt es keinen Bundeszuschuss; regionale Programme sind möglich."
                : "There is no federal grant for PV; regional programmes may be available.";
    }

    public static String euro(int amount, boolean de) {
        NumberFormat format = NumberFormat.getIntegerInstance(de ? Locale.GERMANY : Locale.UK);
        return de ? format.format(amount) + " €" : "€" + format.format(amount);
    }
}
