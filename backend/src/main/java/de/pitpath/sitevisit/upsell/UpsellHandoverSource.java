package de.pitpath.sitevisit.upsell;

import de.pitpath.sitevisit.handover.HandoverModels.OfferInterest;
import de.pitpath.sitevisit.handover.HandoverSources.OfferInterestSource;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Offers the customer said yes to, with their guide prices, for the planner handover. */
@Component
public class UpsellHandoverSource implements OfferInterestSource {

    private final UpsellService upsells;

    public UpsellHandoverSource(UpsellService upsells) {
        this.upsells = upsells;
    }

    @Override
    public List<OfferInterest> offers(UUID visitId) {
        return upsells.get(visitId).offers().stream()
                .filter(offer -> "yes".equals(offer.interested()) && !offer.dismissed())
                .map(UpsellHandoverSource::interest)
                .toList();
    }

    static OfferInterest interest(UpsellResponse.Offer offer) {
        var oneOff = offer.oneOff();
        var monthly = offer.monthly();
        return new OfferInterest(offer.name() == null ? offer.id() : offer.name().en(),
                oneOff == null ? null : oneOff.low(), oneOff == null ? null : oneOff.high(),
                monthly == null ? null : monthly.low(), monthly == null ? null : monthly.high(),
                offer.priceSuffix() == null ? null : offer.priceSuffix().en());
    }
}
