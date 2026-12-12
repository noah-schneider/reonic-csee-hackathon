package de.pitpath.sitevisit.customerchat.funding;

/** Taxable household income as a band. The exact amount is never stored. */
public enum IncomeBand {
    UP_TO_30K(30_000), UP_TO_40K(40_000), UP_TO_50K(50_000), UP_TO_60K(60_000), ABOVE_60K(null), NOT_DISCLOSED(null);

    private final Integer upperEur;

    IncomeBand(Integer upperEur) {
        this.upperEur = upperEur;
    }

    public Integer upperEur() {
        return upperEur;
    }

    /** Maps an amount to its band. Callers must discard the amount afterwards. */
    public static IncomeBand forAmount(long eur) {
        for (IncomeBand band : values()) {
            if (band.upperEur != null && eur <= band.upperEur) return band;
        }
        return ABOVE_60K;
    }
}
