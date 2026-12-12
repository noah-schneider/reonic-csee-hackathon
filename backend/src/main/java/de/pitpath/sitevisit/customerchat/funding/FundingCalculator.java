package de.pitpath.sitevisit.customerchat.funding;

import java.time.LocalDate;
import java.util.List;

/** Pure KfW 458 estimate. All numbers come from {@link FundingRules}. */
public class FundingCalculator {
    private final FundingRules rules;

    public FundingCalculator(FundingRules rules) {
        this.rules = rules;
    }

    public FundingRules rules() {
        return rules;
    }

    public FundingEstimate estimate(FundingAnswers answers, LocalDate applicationDate, Integer plannedCostEur) {
        if (answers.occupancy() == Occupancy.NOT_OWNER) return FundingEstimate.ineligible("not_owner");
        if (answers.permitOlderThan5y() == Answer.NO) return FundingEstimate.ineligible("building_too_new");
        boolean ownerOccupier = answers.occupancy() == Occupancy.OWNER_OCCUPIER;

        int base = rules.basePercent();
        int climate = climateBonus(answers, ownerOccupier, applicationDate);
        int income = incomeBonus(answers, ownerOccupier);
        int cap = income > 0 && income == rules.topIncomeTierPercent()
                ? rules.maxTotalPercentTopIncomeTier() : rules.maxTotalPercent();
        int percent = Math.min(base + climate + income, cap);

        int units = answers.housingUnits() == null || answers.housingUnits() < 1 ? 1 : answers.housingUnits();
        boolean assumed = plannedCostEur == null || plannedCostEur <= 0;
        int cost = assumed ? rules.assumedHeatPumpCostEur() : plannedCostEur;
        int costCap = rules.costCapFor(units);
        int eligibleCost = Math.min(cost, costCap);
        int step = Math.max(1, rules.roundToEur());
        int amount = (int) (Math.round(eligibleCost * (percent / 100.0) / step) * step);
        return new FundingEstimate(true, null, base, climate, income, cap, percent, cost, assumed, costCap,
                eligibleCost, amount, answers.permitOlderThan5y() != Answer.YES);
    }

    private int climateBonus(FundingAnswers answers, boolean ownerOccupier, LocalDate date) {
        var rule = rules.climateSpeedBonus();
        if (rule.requiresOwnerOccupier() && !ownerOccupier) return 0;
        if (rule.requiresWorkingHeating() && answers.heatingWorking() != Answer.YES) return 0;
        HeatingType type = answers.heatingType();
        if (type == null) return 0;
        boolean qualifies = rule.qualifyingHeatingTypes().contains(type)
                || (rule.ageQualifyingHeatingTypes().contains(type) && answers.heatingAgeYears() != null
                && answers.heatingAgeYears() >= rule.minimumAgeYears());
        return qualifies ? rule.percentOn(date) : 0;
    }

    private int incomeBonus(FundingAnswers answers, boolean ownerOccupier) {
        var rule = rules.incomeBonus();
        if (rule.requiresOwnerOccupier() && !ownerOccupier) return 0;
        IncomeBand band = answers.incomeBand();
        if (band == null || band.upperEur() == null) return 0;
        List<FundingRules.Tier> tiers = answers.childWithKindergeld() == Answer.YES ? rule.withChild() : rule.withoutChild();
        return tiers.stream().filter(t -> band.upperEur() <= t.maxIncomeEur()).findFirst()
                .map(FundingRules.Tier::percent).orElse(0);
    }
}
