package de.pitpath.sitevisit.customerchat.funding;

/**
 * The customer's funding answers. {@code heatingAgeYears} is null when not asked yet and
 * {@link #UNKNOWN_AGE} when the customer did not know.
 */
public record FundingAnswers(
        Occupancy occupancy,
        Answer permitOlderThan5y,
        Integer housingUnits,
        HeatingType heatingType,
        Integer heatingAgeYears,
        Answer heatingWorking,
        IncomeBand incomeBand,
        Answer childWithKindergeld
) {
    public static final int UNKNOWN_AGE = -1;

    public static FundingAnswers empty() {
        return new FundingAnswers(null, null, null, null, null, null, null, null);
    }

    public FundingAnswers withOccupancy(Occupancy v) { return new FundingAnswers(v, permitOlderThan5y, housingUnits, heatingType, heatingAgeYears, heatingWorking, incomeBand, childWithKindergeld); }
    public FundingAnswers withPermit(Answer v) { return new FundingAnswers(occupancy, v, housingUnits, heatingType, heatingAgeYears, heatingWorking, incomeBand, childWithKindergeld); }
    public FundingAnswers withUnits(Integer v) { return new FundingAnswers(occupancy, permitOlderThan5y, v, heatingType, heatingAgeYears, heatingWorking, incomeBand, childWithKindergeld); }
    public FundingAnswers withHeatingType(HeatingType v) { return new FundingAnswers(occupancy, permitOlderThan5y, housingUnits, v, heatingAgeYears, heatingWorking, incomeBand, childWithKindergeld); }
    public FundingAnswers withHeatingAge(Integer v) { return new FundingAnswers(occupancy, permitOlderThan5y, housingUnits, heatingType, v, heatingWorking, incomeBand, childWithKindergeld); }
    public FundingAnswers withHeatingWorking(Answer v) { return new FundingAnswers(occupancy, permitOlderThan5y, housingUnits, heatingType, heatingAgeYears, v, incomeBand, childWithKindergeld); }
    public FundingAnswers withIncome(IncomeBand v) { return new FundingAnswers(occupancy, permitOlderThan5y, housingUnits, heatingType, heatingAgeYears, heatingWorking, v, childWithKindergeld); }
    public FundingAnswers withChild(Answer v) { return new FundingAnswers(occupancy, permitOlderThan5y, housingUnits, heatingType, heatingAgeYears, heatingWorking, incomeBand, v); }
}
