# December holdout · frozen before inference

Measure transfer of the evidence fixes to 24 previously unscored residential visits. Use the existing refactor image (238013b978e3) and the evidence-fix image (e03ef8924612). Both were built before any material in this directory existed. Do not select prompts, thresholds or cases from the results. After this comparison the set is a regression set.

## Sampling and labels

- 12 English and 12 German conversations, 12 combined projects and six per single trade. Each visit has a different household, an authored 12–14 turn conversation and one newly generated field photograph. Three include extra correspondence. No images or transcripts were drawn from the 55 visits or the golden set.
- The same assistant designed the examples and labels with knowledge of the fixes. Images were generated from new descriptions using gpt-image-2.6-sunburst and inspected before labels were frozen. This is a targeted synthetic challenge, with short, relatively clear conversations and sparse photos. It cannot estimate field prevalence or full-checklist accuracy.
- Score only the 193 preselected fields listed in each visit's key assertions. Omitted questions are unlabelled. The pipeline sees the visit inputs, checklist and terminology. Reference material is opened after inference. The semantic grader and Langfuse are off. No post-hoc grading or exclusions.
- Verify every registered file against SHA256SUMS before and after the run. Use the 55-visit inference settings, with the project response cache enabled. Alternate which build processes a visit first and allow the second build to reuse identical requests. Never compare the resulting elapsed times as cold latency.

## Measures

1. **Registration** requires the correct status and option on each active form. Report the 24 shared choices separately from distinct and limited selections, single-trade choices, explicit deferrals and omissions. Check whether a decision leaks onto a deferred form.
2. **Missing evidence** counts review requests and fills on the 51 fields without evidence. Break out 25 missing views. Check the opposite error on 20 explicitly pending decisions and three requested retakes. An open request must have the right status with no unsupported value.
3. **Conflicts** require the dispute status, the exact supported value and citations to both media. Also count detection alone and extra conflicts on the 11 corresponding non-disputed facts. A corrected, withdrawn or other-property statement does not establish a current dispute. Score each registration copy and also report how many distinct disputed visits got every affected copy right.
4. **Other controls** are 24 ordinary decisions and 13 photographed fields. Empty values are equivalent to empty attachments. Sets are unordered. Meter identifiers must match exactly apart from case and surrounding spaces. A citation audit checks file and quote existence. It cannot prove the evidence supports an inference.

Use the built-in deterministic scorer and visualizer validation. Report exact status-and-value counts over all targets and on non-missing targets. Report paired gains and losses and give visits equal weight in a secondary analysis. Use 10,000 paired visit bootstrap resamples (seed 20261212) for the pooled change, keeping all fields of each visit together. This interval describes sampling variability in these cases, without estimating variation from repeated model calls. Count a failed visit as a failure and disclose it.
