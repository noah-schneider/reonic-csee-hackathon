package de.pitpath.sitevisit.customerchat.funding;

import de.pitpath.sitevisit.customerchat.funding.FundingQuestions.Step;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FundingQuestionsTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 12);
    private final FundingRules rules = FundingRules.load();

    private FundingAnswers answer(Step step, String reply, FundingAnswers a) {
        return FundingQuestions.apply(step, reply, a, TODAY).orElseThrow(() -> new AssertionError(step + ": " + reply));
    }

    @Test
    void asksOnlyWhatChangesTheEstimate() {
        var a = FundingAnswers.empty();
        assertThat(FundingQuestions.next(a, rules)).contains(Step.OCCUPANCY);
        a = answer(Step.OCCUPANCY, "1", a);
        assertThat(FundingQuestions.next(a, rules)).contains(Step.PERMIT);
        a = answer(Step.PERMIT, "Ja", a);
        a = answer(Step.UNITS, "Einfamilienhaus", a);
        assertThat(a.housingUnits()).isEqualTo(1);
        a = answer(Step.HEATING_TYPE, "2", a);
        assertThat(a.heatingType()).isEqualTo(HeatingType.GAS);
        assertThat(FundingQuestions.next(a, rules)).contains(Step.HEATING_AGE);
        a = answer(Step.HEATING_AGE, "Baujahr 1998", a);
        assertThat(a.heatingAgeYears()).isEqualTo(28);
        assertThat(FundingQuestions.next(a, rules)).contains(Step.HEATING_WORKING);
        a = answer(Step.HEATING_WORKING, "ja läuft noch", a);
        a = answer(Step.INCOME, "2", a);
        assertThat(a.incomeBand()).isEqualTo(IncomeBand.UP_TO_40K);
        assertThat(FundingQuestions.next(a, rules)).contains(Step.CHILD);
        a = answer(Step.CHILD, "nein", a);
        assertThat(FundingQuestions.next(a, rules)).isEmpty();
    }

    @Test
    void skipsQuestionsThatCannotMatter() {
        var young = new FundingAnswers(Occupancy.OWNER_OCCUPIER, Answer.YES, 1, HeatingType.GAS, 12, null, null, null);
        assertThat(FundingQuestions.next(young, rules)).contains(Step.INCOME);
        var other = new FundingAnswers(Occupancy.OWNER_OCCUPIER, Answer.YES, 1, HeatingType.OTHER, null, null, IncomeBand.UP_TO_30K, null);
        assertThat(FundingQuestions.next(other, rules)).isEmpty();
        var landlord = new FundingAnswers(Occupancy.OWNER_NOT_OCCUPIER, Answer.YES, 4, null, null, null, null, null);
        assertThat(FundingQuestions.next(landlord, rules)).isEmpty();
        var tenant = new FundingAnswers(Occupancy.NOT_OWNER, null, null, null, null, null, null, null);
        assertThat(FundingQuestions.next(tenant, rules)).isEmpty();
    }

    @Test
    void readsNumbersKeywordsAndAmountsButKeepsOnlyTheBand() {
        var a = FundingAnswers.empty();
        assertThat(answer(Step.INCOME, "ca. 38.000 € im Jahr", a).incomeBand()).isEqualTo(IncomeBand.UP_TO_40K);
        assertThat(answer(Step.INCOME, "so 45k", a).incomeBand()).isEqualTo(IncomeBand.UP_TO_50K);
        assertThat(answer(Step.INCOME, "72000", a).incomeBand()).isEqualTo(IncomeBand.ABOVE_60K);
        assertThat(answer(Step.INCOME, "6", a).incomeBand()).isEqualTo(IncomeBand.NOT_DISCLOSED);
        assertThat(answer(Step.INCOME, "Möchte ich nicht sagen", a).incomeBand()).isEqualTo(IncomeBand.NOT_DISCLOSED);
        assertThat(answer(Step.INCOME, "1.", a).incomeBand()).isEqualTo(IncomeBand.UP_TO_30K);
        assertThat(answer(Step.HEATING_TYPE, "Gasetagenheizung", a).heatingType()).isEqualTo(HeatingType.GAS_FLOOR);
        assertThat(answer(Step.HEATING_TYPE, "Ölheizung, alter Kessel", a).heatingType()).isEqualTo(HeatingType.OIL);
        assertThat(answer(Step.HEATING_TYPE, "Pellets", a).heatingType()).isEqualTo(HeatingType.BIOMASS);
        assertThat(answer(Step.HEATING_AGE, "weiß ich nicht", a).heatingAgeYears()).isEqualTo(FundingAnswers.UNKNOWN_AGE);
        assertThat(answer(Step.HEATING_AGE, "etwa 25 Jahre", a).heatingAgeYears()).isEqualTo(25);
        assertThat(answer(Step.PERMIT, "keine Ahnung", a).permitOlderThan5y()).isEqualTo(Answer.UNKNOWN);
        assertThat(answer(Step.OCCUPANCY, "Ja", a).occupancy()).isEqualTo(Occupancy.OWNER_OCCUPIER);
        assertThat(answer(Step.UNITS, "3 Wohnungen", a).housingUnits()).isEqualTo(3);
        assertThat(FundingQuestions.apply(Step.OCCUPANCY, "vielleicht", a, TODAY)).isEmpty();
        assertThat(FundingQuestions.apply(Step.HEATING_TYPE, "9", a, TODAY)).isEmpty();
        assertThat(FundingQuestions.isStop("Stopp")).isTrue();
        assertThat(FundingQuestions.isStop("stop asking about the roof")).isFalse();
    }
}
