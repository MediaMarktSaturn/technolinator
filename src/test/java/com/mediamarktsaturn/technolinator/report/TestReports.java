package com.mediamarktsaturn.technolinator.report;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.SortedMap;

final class TestReports {

    static final Instant T0 = Instant.parse("2026-03-01T10:00:00Z");
    static final String REPO = "acme/shop";

    private TestReports() {
    }

    static FailureReport.ToolFailure failure(String project, String errorLine, String excerpt) {
        return new FailureReport.ToolFailure(project, "cdxgen -o bom.json", 1, excerpt, FailureClassifier.hash(errorLine), FailureKind.REPO_ACTIONABLE);
    }

    static FailureReport.ToolFailure failureWithEnvironment(String project, String location, SortedMap<String, String> environment) {
        return failureWithEnvironment(project, location, environment, List.of());
    }

    static FailureReport.ToolFailure failureWithEnvironment(String project, String location, SortedMap<String, String> environment, List<String> excludes) {
        return new FailureReport.ToolFailure(project, "cdxgen --spec-version 1.7 -o sbom.json -r --project-name " + project + " --no-validate", 1,
            List.of(), "[ERROR] boom", FailureClassifier.hash(project), FailureKind.REPO_ACTIONABLE, location, environment, excludes);
    }

    static FailureReport report(Instant started, String errorLine) {
        return report(started, "sha-" + started.getEpochSecond(), failure("shop", errorLine, "[INFO] build\n[ERROR] " + errorLine));
    }

    static FailureReport report(Instant started, String sha, FailureReport.ToolFailure... failures) {
        return new FailureReport(REPO, "https://github.com/acme/shop", "main", Optional.of(sha), started, "trace01", List.of(failures));
    }
}
