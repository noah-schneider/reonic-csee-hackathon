package de.pitpath.sitevisit.eval;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class EvalCliRunner implements ApplicationRunner {

    private final EvalScoringService scoring;
    private final ConfigurableApplicationContext context;

    @Override
    public void run(ApplicationArguments args) {
        if (!args.containsOption("eval")) return;
        int exitCode;
        try {
            List<String> cases = args.getOptionValues("cases") == null ? List.of()
                    : args.getOptionValues("cases").stream().flatMap(value -> Arrays.stream(value.split(",")))
                    .map(String::trim).toList();
            String label = args.getOptionValues("label") == null || args.getOptionValues("label").isEmpty()
                    ? null : args.getOptionValues("label").getFirst();
            EvalScoringService.Report report = scoring.run(cases, label, this::printCase);
            System.out.printf("Evaluation %s completed (%d visits)%n", report.label(), report.cases().size());
            exitCode = report.cases().stream().anyMatch(result -> result.error() != null) ? 1 : 0;
        } catch (RuntimeException e) {
            System.err.println("Evaluation could not start: " + e.getClass().getSimpleName());
            exitCode = 1;
        }
        int code = exitCode;
        System.exit(SpringApplication.exit(context, () -> code));
    }

    private void printCase(EvalScoringService.CaseResult result) {
        System.out.printf("%s %s trace=%s%n", result.caseId(), result.category(), result.traceId());
        result.scores().forEach((name, value) -> System.out.printf(Locale.ROOT, "  %s=%.6f%n", name, value));
        result.failures().forEach(failure -> System.out.println("  " + failure));
        result.items().stream().filter(item -> !item.statusMatches() || !item.valueMatches()).forEach(item ->
                System.out.printf("  %s [%s]: expected=%s, actual=%s, value=%s%n", item.title(),
                        item.itemId(), item.expectedStatus().wire(), item.actualStatus().wire(),
                        item.valueMatches() ? "match" : "differs"));
    }
}
