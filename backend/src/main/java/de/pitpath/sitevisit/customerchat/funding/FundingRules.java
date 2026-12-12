package de.pitpath.sitevisit.customerchat.funding;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

/** KfW 458 rules, loaded from {@code customerchat/funding-rules.json}. Date-dependent values are data, not code. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FundingRules(
        String program,
        LocalDate asOf,
        String source,
        int basePercent,
        int minimumBuildingPermitAgeYears,
        ClimateSpeedBonus climateSpeedBonus,
        IncomeBonus incomeBonus,
        int maxTotalPercent,
        int topIncomeTierPercent,
        int maxTotalPercentTopIncomeTier,
        List<CostCap> eligibleCostCaps,
        int assumedHeatPumpCostEur,
        int roundToEur
) {
    public static final String RESOURCE = "/customerchat/funding-rules.json";

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ClimateSpeedBonus(List<Period> schedule, boolean requiresOwnerOccupier, boolean requiresWorkingHeating,
                                    List<HeatingType> qualifyingHeatingTypes, List<HeatingType> ageQualifyingHeatingTypes,
                                    int minimumAgeYears) {
        /** The percentage in force on the application date, or 0 before the first period starts. */
        public int percentOn(LocalDate date) {
            return schedule.stream().filter(p -> !p.from().isAfter(date))
                    .max(Comparator.comparing(Period::from)).map(Period::percent).orElse(0);
        }
    }

    public record Period(LocalDate from, int percent) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record IncomeBonus(boolean requiresOwnerOccupier, List<Tier> withoutChild, List<Tier> withChild) {}

    public record Tier(int maxIncomeEur, int percent) {}

    public record CostCap(int fromUnit, Integer toUnit, int eur) {}

    public static FundingRules load() {
        try (InputStream in = FundingRules.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("Missing " + RESOURCE);
            return new ObjectMapper().registerModule(new JavaTimeModule()).readValue(in, FundingRules.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Sum of the per-unit caps for a building with the given number of housing units. */
    public int costCapFor(int units) {
        int total = 0;
        for (int unit = 1; unit <= Math.max(1, units); unit++) {
            final int u = unit;
            total += eligibleCostCaps.stream()
                    .filter(c -> u >= c.fromUnit() && (c.toUnit() == null || u <= c.toUnit()))
                    .mapToInt(CostCap::eur).findFirst().orElse(0);
        }
        return total;
    }
}
