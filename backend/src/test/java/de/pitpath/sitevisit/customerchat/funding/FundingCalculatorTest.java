package de.pitpath.sitevisit.customerchat.funding;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FundingCalculatorTest {
    private static final LocalDate AUGUST_2026 = LocalDate.of(2026, 8, 1);
    private final FundingCalculator calculator = new FundingCalculator(FundingRules.load());

    private static FundingAnswers ownerOccupier(HeatingType heating, Integer age, Answer working, IncomeBand income, Answer child) {
        return new FundingAnswers(Occupancy.OWNER_OCCUPIER, Answer.YES, 1, heating, age, working, income, child);
    }

    @Test
    void rulesCarryTheirDateAndSource() {
        var rules = calculator.rules();
        assertThat(rules.asOf()).isEqualTo(LocalDate.of(2026, 7, 21));
        assertThat(rules.source()).startsWith("https://www.kfw.de/inlandsfoerderung/Privatpersonen/Bestehende-Immobilie/");
    }

    @Test
    void workingOilHeatingWithoutIncomeBonusHitsTheSeventyPercentCap() {
        // 30 base + 16 climate + 30 income (<= 40k, no child) = 76, capped at 70.
        var e = calculator.estimate(ownerOccupier(HeatingType.OIL, 25, Answer.YES, IncomeBand.UP_TO_40K, Answer.NO), AUGUST_2026, null);
        assertThat(e.eligible()).isTrue();
        assertThat(e.climatePercent()).isEqualTo(16);
        assertThat(e.incomePercent()).isEqualTo(30);
        assertThat(e.capPercent()).isEqualTo(70);
        assertThat(e.percent()).isEqualTo(70);
        assertThat(e.costAssumed()).isTrue();
        assertThat(e.eligibleCostEur()).isEqualTo(28_000);
        assertThat(e.amountEur()).isEqualTo(19_600);
        assertThat(FundingQuestions.estimateMessage(e, true, false))
                .startsWith("Ihre Förderung: ca. 19.600 € (70 %). Unverbindliche Schätzung, verbindlich ist nur die Zusage der KfW.")
                .contains("Annahme");
    }

    @Test
    void topIncomeTierRaisesTheCapToEightyPercent() {
        // 30 + 16 + 40 = 86, capped at 80 because the income bonus is the 40% tier.
        var e = calculator.estimate(ownerOccupier(HeatingType.COAL, null, Answer.YES, IncomeBand.UP_TO_30K, Answer.NO), AUGUST_2026, 40_000);
        assertThat(e.capPercent()).isEqualTo(80);
        assertThat(e.percent()).isEqualTo(80);
        assertThat(e.amountEur()).isEqualTo(22_400);
        assertThat(e.costAssumed()).isFalse();
    }

    @Test
    void childMovesTheIncomeThresholdsUp() {
        var without = calculator.estimate(ownerOccupier(HeatingType.OTHER, null, null, IncomeBand.UP_TO_40K, Answer.NO), AUGUST_2026, 28_000);
        var with = calculator.estimate(ownerOccupier(HeatingType.OTHER, null, null, IncomeBand.UP_TO_40K, Answer.YES), AUGUST_2026, 28_000);
        assertThat(without.incomePercent()).isEqualTo(30);
        assertThat(with.incomePercent()).isEqualTo(40);
        assertThat(with.percent()).isEqualTo(70);
        var sixty = calculator.estimate(ownerOccupier(HeatingType.OTHER, null, null, IncomeBand.UP_TO_60K, Answer.YES), AUGUST_2026, 28_000);
        assertThat(sixty.incomePercent()).isEqualTo(10);
        var sixtyNoChild = calculator.estimate(ownerOccupier(HeatingType.OTHER, null, null, IncomeBand.UP_TO_60K, Answer.NO), AUGUST_2026, 28_000);
        assertThat(sixtyNoChild.incomePercent()).isZero();
        assertThat(sixtyNoChild.percent()).isEqualTo(30);
        var undisclosed = calculator.estimate(ownerOccupier(HeatingType.OTHER, null, null, IncomeBand.NOT_DISCLOSED, null), AUGUST_2026, 28_000);
        assertThat(undisclosed.incomePercent()).isZero();
    }

    @Test
    void climateBonusDropsToTwelvePercentFromFebruary2027() {
        var answers = ownerOccupier(HeatingType.NIGHT_STORAGE, null, Answer.YES, IncomeBand.ABOVE_60K, null);
        assertThat(calculator.estimate(answers, LocalDate.of(2027, 1, 31), null).climatePercent()).isEqualTo(16);
        assertThat(calculator.estimate(answers, LocalDate.of(2027, 2, 1), null).climatePercent()).isEqualTo(12);
        assertThat(calculator.estimate(answers, LocalDate.of(2027, 2, 1), null).percent()).isEqualTo(42);
    }

    @Test
    void gasAndBiomassNeedTwentyYearsAndEveryHeatingMustStillWork() {
        assertThat(calculator.estimate(ownerOccupier(HeatingType.GAS, 20, Answer.YES, IncomeBand.ABOVE_60K, null), AUGUST_2026, null).climatePercent()).isEqualTo(16);
        assertThat(calculator.estimate(ownerOccupier(HeatingType.GAS, 19, Answer.YES, IncomeBand.ABOVE_60K, null), AUGUST_2026, null).climatePercent()).isZero();
        assertThat(calculator.estimate(ownerOccupier(HeatingType.BIOMASS, FundingAnswers.UNKNOWN_AGE, Answer.YES, IncomeBand.ABOVE_60K, null), AUGUST_2026, null).climatePercent()).isZero();
        assertThat(calculator.estimate(ownerOccupier(HeatingType.GAS_FLOOR, null, Answer.YES, IncomeBand.ABOVE_60K, null), AUGUST_2026, null).climatePercent()).isEqualTo(16);
        assertThat(calculator.estimate(ownerOccupier(HeatingType.OIL, 30, Answer.NO, IncomeBand.ABOVE_60K, null), AUGUST_2026, null).climatePercent()).isZero();
        assertThat(calculator.estimate(ownerOccupier(HeatingType.OIL, 30, Answer.UNKNOWN, IncomeBand.ABOVE_60K, null), AUGUST_2026, null).climatePercent()).isZero();
    }

    @Test
    void landlordsGetTheBaseRateAndNonOwnersOrNewBuildingsNothing() {
        var landlord = new FundingAnswers(Occupancy.OWNER_NOT_OCCUPIER, Answer.YES, 1, HeatingType.OIL, null, Answer.YES, IncomeBand.UP_TO_30K, Answer.NO);
        var e = calculator.estimate(landlord, AUGUST_2026, null);
        assertThat(e.percent()).isEqualTo(30);
        assertThat(e.amountEur()).isEqualTo(8_400);
        var tenant = new FundingAnswers(Occupancy.NOT_OWNER, null, null, null, null, null, null, null);
        assertThat(calculator.estimate(tenant, AUGUST_2026, null).eligible()).isFalse();
        var newBuilding = new FundingAnswers(Occupancy.OWNER_OCCUPIER, Answer.NO, 1, null, null, null, null, null);
        assertThat(calculator.estimate(newBuilding, AUGUST_2026, null).ineligibleReason()).isEqualTo("building_too_new");
        var unknownPermit = new FundingAnswers(Occupancy.OWNER_OCCUPIER, Answer.UNKNOWN, 1, HeatingType.OTHER, null, null, IncomeBand.ABOVE_60K, null);
        var unconfirmed = calculator.estimate(unknownPermit, AUGUST_2026, null);
        assertThat(unconfirmed.eligible()).isTrue();
        assertThat(unconfirmed.permitUnconfirmed()).isTrue();
        assertThat(FundingQuestions.estimateMessage(unconfirmed, true, true))
                .contains("Bauantrag").contains("Für PV gibt es keinen Bundeszuschuss; regionale Programme sind möglich.");
    }

    @Test
    void eligibleCostsDependOnTheNumberOfHomes() {
        var rules = calculator.rules();
        assertThat(rules.costCapFor(1)).isEqualTo(28_000);
        assertThat(rules.costCapFor(2)).isEqualTo(43_000);
        assertThat(rules.costCapFor(6)).isEqualTo(103_000);
        assertThat(rules.costCapFor(7)).isEqualTo(111_000);
        assertThat(rules.costCapFor(10)).isEqualTo(135_000);
        var threeHomes = new FundingAnswers(Occupancy.OWNER_OCCUPIER, Answer.YES, 3, HeatingType.OTHER, null, null, IncomeBand.ABOVE_60K, null);
        var e = calculator.estimate(threeHomes, AUGUST_2026, 50_000);
        assertThat(e.eligibleCostEur()).isEqualTo(50_000);
        assertThat(e.amountEur()).isEqualTo(15_000);
        var big = calculator.estimate(threeHomes, AUGUST_2026, 90_000);
        assertThat(big.eligibleCostEur()).isEqualTo(58_000);
        assertThat(big.amountEur()).isEqualTo(17_400);
    }

    @Test
    void amountsAreRoundedToTheConfiguredStep() {
        var answers = new FundingAnswers(Occupancy.OWNER_OCCUPIER, Answer.YES, 1, HeatingType.OTHER, null, null, IncomeBand.UP_TO_50K, Answer.NO);
        // 40% of 21,234 = 8,493.6 -> 8,500
        assertThat(calculator.estimate(answers, AUGUST_2026, 21_234).amountEur()).isEqualTo(8_500);
        assertThat(FundingQuestions.euro(8_500, false)).isEqualTo("€8,500");
    }
}
