package de.pitpath.sitevisit.pipeline.impl;

/** Keep the writer and both independent checks aligned on what a site-visit answer asserts. */
final class PlanningEvidence {
    private PlanningEvidence() {}

    static final String FIELD_MEANING = """
            Record a preliminary site survey. Read the question in context.
            - For access arrangements, an explicit site-specific offer or refusal to let the crew
              set up there answers the planning question. Record it as reported. An unmeasured
              site or movable clutter alone does not invalidate permission. Keep practical checks
              separate. Permission never certifies load bearing, clearances or technical safety.
              A wish, a conditional offer awaiting consent or an unrelated view is insufficient.
            - A claim of unobstructed space is a physical assertion, distinct from permission.
              A fixed obstruction across the claimed space can refute that assertion even if a
              specialist might find another solution. Do not infer technical impossibility.
            - Equipment checkboxes inventory the installed types. An explicit denial of a type
              conflicts with a clearly installed example of it. Check each component separately.
              A specifically named local device corroborated by a matching view can coexist with
              a different central device. A vague label or generic shape alone cannot prove subtype.
              Installation does not prove active operation. Respect explicit questions about use.
            """;

    static final String DISPUTES = """
            Separate the verifiable assertion from the eventual decision.
            A material physical claim about the condition or suitability being assessed can be
            visibly contradicted while the remedy remains unknown. Check the actual work area or
            equipment. Age alone, suspected defects and missing views do not prove a contradiction.
            Counts and incidental details do not override a preference, permission or agreed action.
            The existence of another object, an unreadable label or uncertain association with an
            enclosure cannot dispute an identifier. Require a different legible ID on the same device.
            """;
}
