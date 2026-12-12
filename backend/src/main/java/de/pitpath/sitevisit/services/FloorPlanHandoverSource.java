package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.handover.HandoverModels.FloorPlan;
import de.pitpath.sitevisit.handover.HandoverSources.FloorPlanSource;
import de.pitpath.sitevisit.repositories.VisitFloorPlanRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** The visit's uploaded floor plans for the planner handover, oldest first, embedded as uploaded. */
@Component
public class FloorPlanHandoverSource implements FloorPlanSource {

    /** Keeps the PDF small enough to send. Later plans stay available in the app. */
    static final int MAX_PLANS = 6;

    private final VisitFloorPlanRepository plans;
    private final FloorPlanService service;

    public FloorPlanHandoverSource(VisitFloorPlanRepository plans, FloorPlanService service) {
        this.plans = plans;
        this.service = service;
    }

    @Override
    public List<FloorPlan> floorPlans(UUID visitId) {
        return plans.findByVisitIdOrderByCreatedAtAsc(visitId).stream().limit(MAX_PLANS)
                .map(plan -> new FloorPlan(plan.getFilename(), plan.getContentType(), service.read(plan)))
                .toList();
    }
}
