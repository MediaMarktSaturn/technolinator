package com.mediamarktsaturn.technolinator.report;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static com.mediamarktsaturn.technolinator.report.TestReports.T0;
import static com.mediamarktsaturn.technolinator.report.TestReports.failure;
import static com.mediamarktsaturn.technolinator.report.TestReports.report;
import static org.assertj.core.api.Assertions.assertThat;

class StatusReportRendererTest {

    private static final String MARKER = "[//]: # (Technolinator)";

    @Test
    void issueBodyShowsEverythingNeeded() {
        var body = StatusReportRenderer.issueBody(report(T0, "Could not resolve foo:bar"), T0.minusSeconds(86_400), List.of("@acme/owners"));

        assertThat(StatusMarker.parse(body)).hasValueSatisfying(m -> {
            assertThat(m.state()).isEqualTo(StatusMarker.State.FAILED);
            assertThat(m.started()).isEqualTo(T0);
        });
        assertThat(body).startsWith("<!-- technolinator:status")
            .contains("SBOM creation is failing on `main`")
            .contains("2026-02-28 10:00 UTC")
            .contains("[`sha-1772")
            .contains("/commit/sha-")
            .contains("trace01")
            .doesNotContain("Key error")
            .doesNotContain("Exit code")
            .doesNotContain("What happened")
            .doesNotContain("How to fix")
            .doesNotContain("probably")
            .contains("<summary>Log excerpt</summary>")
            .contains("[ERROR] Could not resolve foo:bar")
            .contains("cc @acme/owners")
            .contains("reporting.issues: false");
    }

    @Test
    void titleIsStable() {
        assertThat(StatusReportRenderer.issueTitle("main")).isEqualTo("Technolinator: SBOM creation fails on main");
    }

    @Test
    void backticksInLogsCannotBreakOutOfTheCodeBlock() {
        var excerpt = "line\n```\n# injected heading\n[x](http://evil)\n````\nend";
        var body = StatusReportRenderer.issueBody(report(T0, "sha", failure("shop", "err with ` and ``` ticks", excerpt)), T0, List.of());

        assertThat(body).contains("`````\n" + excerpt + "\n`````");
    }

    @Test
    void sizeIsCappedForHugeExcerptsAndManyFailures() {
        var failures = new ArrayList<FailureReport.ToolFailure>();
        for (var i = 0; i < 12; i++) {
            failures.add(failure("module-" + i, "error " + i, "x".repeat(200_000)));
        }
        var report = report(T0, "abc", failures.toArray(FailureReport.ToolFailure[]::new));

        var issue = StatusReportRenderer.issueBody(report, T0, List.of());
        var comment = StatusReportRenderer.pullRequestFailureComment(report, true, "other ".repeat(2000), MARKER);

        assertThat(issue.length()).isLessThan(StatusReportRenderer.MAX_BODY_LENGTH + 5_000).isLessThan(65_536);
        assertThat(comment.length()).isLessThan(65_536);
        assertThat(issue).contains("7 more failing projects not shown").contains("module-0").contains("### `module-4`").doesNotContain("### `module-5`");
        assertThat(comment).endsWith(MARKER);
    }

    @Test
    void otherContentIsKeptIntactAsLongAsTheCommentFits() {
        var other = "vulnerability\n".repeat(3_000);
        var report = report(T0, "abc", failure("shop", "error", "short log"));

        var comment = StatusReportRenderer.pullRequestFailureComment(report, true, other, MARKER);

        assertThat(other.length()).isGreaterThan(StatusReportRenderer.MAX_OTHER_CONTENT_LENGTH);
        assertThat(comment).contains(other.strip()).doesNotContain("The report is truncated").endsWith(MARKER);
        assertThat(comment.length()).isLessThan(65_536);
    }

    @Test
    void hugeOtherContentCannotExceedTheLimitOfGitHub() {
        var other = "vulnerability\n".repeat(100_000);
        var report = report(T0, "abc", failure("shop", "error", "x".repeat(200_000)));

        var failureComment = StatusReportRenderer.pullRequestFailureComment(report, true, other, MARKER);
        var recoveredComment = StatusReportRenderer.pullRequestRecoveredComment(T0, Optional.of("abc"), other, MARKER);

        assertThat(failureComment.length()).isLessThan(65_536);
        assertThat(failureComment).endsWith(MARKER).contains("The report is truncated");
        assertThat(recoveredComment.length()).isLessThan(65_536);
        assertThat(recoveredComment).endsWith(MARKER).contains("The report is truncated");
    }

    @Test
    void hiddenProjectsAreListedLimited() {
        var failures = new ArrayList<FailureReport.ToolFailure>();
        for (var i = 0; i < 30; i++) {
            failures.add(failure("module-" + i, "error " + i, ""));
        }
        var report = report(T0, "abc", failures.toArray(FailureReport.ToolFailure[]::new));

        var body = StatusReportRenderer.issueBody(report, T0, List.of());

        assertThat(body).contains("25 more failing projects not shown").contains("`module-14`, ...").doesNotContain("module-15");
    }

    @Test
    void causeChangedCommentListsLimitedFailures() {
        var failures = new ArrayList<FailureReport.ToolFailure>();
        for (var i = 0; i < 30; i++) {
            failures.add(failure("module-" + i, "error " + i, ""));
        }

        var comment = StatusReportRenderer.issueCauseChangedComment(report(T0, "abc", failures.toArray(FailureReport.ToolFailure[]::new)));

        assertThat(comment).contains("`module-4`").doesNotContain("module-5").contains("- and 25 more");
    }

    @Test
    void titleAndInlineCodeAreLimited() {
        assertThat(StatusReportRenderer.issueTitle("b".repeat(1000)).length()).isEqualTo(StatusReportRenderer.MAX_TITLE_LENGTH);
        assertThat(StatusReportRenderer.code("a\nb\r\nc")).isEqualTo("`a b c`");
        assertThat(StatusReportRenderer.code("x".repeat(5000)).length()).isLessThan(StatusReportRenderer.MAX_INLINE_LENGTH + 20);
    }

    @Test
    void limitCutsAtLineEndsAndKeepsShortContent() {
        assertThat(StatusReportRenderer.limit("short", 100)).isEqualTo("short");

        var limited = StatusReportRenderer.limit("line\n".repeat(1000), 500);

        assertThat(limited.length()).isLessThanOrEqualTo(500);
        assertThat(limited).startsWith("line\nline").contains("The report is truncated");
    }

    @Test
    void forkPullRequestsOmitLogsAndKeyErrorLine() {
        var secretish = "customer-internal-artifact-name";
        var report = report(T0, "sha", failure("shop", "Could not resolve " + secretish, "[ERROR] " + secretish));

        var comment = StatusReportRenderer.pullRequestFailureComment(report, false, null, MARKER);

        assertThat(comment).doesNotContain(secretish).doesNotContain("Log excerpt")
            .contains("Logs are not shown for pull requests from forks")
            .contains("**Command:** `cdxgen -o bom.json`");
    }

    @Test
    void notesOfTechnolinatorAreShown() {
        var failure = new FailureReport.ToolFailure("shop", "cdxgen -o bom.json", 1, List.of("The `prepare` script of this project was not run."),
            "log", "hash", FailureKind.REPO_ACTIONABLE, "", null, null);

        assertThat(StatusReportRenderer.issueBody(report(T0, "sha", failure), T0, List.of()))
            .contains("**Note:** The `prepare` script of this project was not run.");
    }

    @Test
    void timeoutsAreToldEvenWithoutLogs() {
        var timeout = new FailureReport.ToolFailure("acme/shop", "", null, List.of("The analysis did not finish in time."), "", "hash",
            FailureKind.TIMEOUT, "", null, null);

        assertThat(StatusReportRenderer.pullRequestFailureComment(report(T0, "sha", timeout), false, null, MARKER))
            .contains("**Note:** The analysis did not finish in time.");
    }

    private static final java.util.SortedMap<String, String> ENVIRONMENT = new java.util.TreeMap<>(java.util.Map.of(
        "PATH", "/app/sdks/bin:/usr/bin", "GITHUB_TOKEN", "***", "JAVA_HOME", "/opt/it's", "MVN_ARGS", "-B -ntp", "bad name; rm -rf ~", "x"));

    @Test
    void issueExplainsHowToRunCdxgenLocally() {
        var failure = TestReports.failureWithEnvironment("importer", "services/importer", ENVIRONMENT, List.of(".github", "mvnw", "docs/it's"));

        var body = StatusReportRenderer.issueBody(report(T0, "sha1", failure), T0, List.of());

        assertThat(body).contains("<summary>Reproduce locally</summary>")
            .contains("](" + StatusReportRenderer.TOOLS_DOCS_URL + ")")
            .contains("# 1. a clean checkout")
            .contains("git clone 'https://github.com/acme/shop.git' repo && cd repo")
            .contains("git checkout 'sha1'")
            .contains("# 2. the folder which is analysed\ncd 'services/importer'")
            .contains("# 3. what Technolinator removes from the analysed folder beforehand\nrm -rf -- '.github' 'mvnw' 'docs/it'\\''s'")
            .contains("# 4. the environment passed to cdxgen")
            .contains("export GITHUB_TOKEN='***'")
            .contains("export MVN_ARGS='-B -ntp'")
            .contains("export JAVA_HOME='/opt/it'\\''s'")
            .contains("# 5. cdxgen\ncdxgen --spec-version 1.7 -o sbom.json -r --project-name importer --no-validate")
            .doesNotContain("export PATH").doesNotContain("/app/sdks")
            .doesNotContain("rm -rf ~");
        assertThat(body.indexOf("export GITHUB_TOKEN")).isLessThan(body.indexOf("export JAVA_HOME")).isLessThan(body.indexOf("export MVN_ARGS"));
    }

    @Test
    void unsafeExcludesAreNeverPutIntoTheScript() {
        var failure = TestReports.failureWithEnvironment("shop", "", ENVIRONMENT, List.of("../outside", "/etc", "~", ".", "a/../../b", " ", "target"));

        var body = StatusReportRenderer.issueBody(report(T0, "sha1", failure), T0, List.of());

        assertThat(body).contains("rm -rf -- 'target'\n").doesNotContain("outside").doesNotContain("/etc").doesNotContain("a/../../b");
    }

    @Test
    void noStepForFolderOrExcludesIfThereAreNone() {
        var body = StatusReportRenderer.issueBody(report(T0, "sha1", TestReports.failureWithEnvironment("shop", "", ENVIRONMENT)), T0, List.of());

        assertThat(body).contains("# 2. the environment passed to cdxgen").contains("# 3. cdxgen").doesNotContain("rm -rf").doesNotContain("prepare script");
    }

    @Test
    void prepareScriptIsRunAheadOfCdxgen() {
        var base = TestReports.failureWithEnvironment("shop", "", ENVIRONMENT);
        var script = "echo \"preparing\"\nmvn -q install\n";
        var failure = new FailureReport.ToolFailure(base.project(), base.command(), base.exitCode(), base.notes(), base.excerpt(), base.errorHash(),
            base.kind(), base.location(), base.environment(), base.excludes(), script);

        var body = StatusReportRenderer.issueBody(report(T0, "sha1", failure), T0, List.of());

        assertThat(body).contains("# 3. the prepare script of the repository configuration")
            .contains("bash -euo pipefail - <<'TECHNOLINATOR_PREPARE'\necho \"preparing\"\nmvn -q install\nTECHNOLINATOR_PREPARE\n")
            .contains("# 4. cdxgen");
        assertThat(body.indexOf("export JAVA_HOME")).isLessThan(body.indexOf("export TECHNOLINATOR_SCRATCH"));
        assertThat(body.indexOf("<<'TECHNOLINATOR_PREPARE'")).isLessThan(body.lastIndexOf("cdxgen --spec-version"));
    }

    @Test
    void prepareScriptCannotEndTheHeredocEarly() {
        var base = TestReports.failureWithEnvironment("shop", "", ENVIRONMENT);
        var failure = new FailureReport.ToolFailure(base.project(), base.command(), base.exitCode(), base.notes(), base.excerpt(), base.errorHash(),
            base.kind(), base.location(), base.environment(), base.excludes(), "echo hi\nTECHNOLINATOR_PREPARE\necho ho");

        var body = StatusReportRenderer.issueBody(report(T0, "sha1", failure), T0, List.of());

        assertThat(body).contains("<<'TECHNOLINATOR_PREPARE_'").contains("echo ho\nTECHNOLINATOR_PREPARE_\n");
    }

    @Test
    void hugePrepareScriptIsNotShown() {
        var base = TestReports.failureWithEnvironment("shop", "", ENVIRONMENT);
        var failure = new FailureReport.ToolFailure(base.project(), base.command(), base.exitCode(), base.notes(), base.excerpt(), base.errorHash(),
            base.kind(), base.location(), base.environment(), base.excludes(), "echo x\n".repeat(StatusReportRenderer.MAX_PREPARE_SCRIPT_LENGTH));

        var body = StatusReportRenderer.issueBody(report(T0, "sha1", failure), T0, List.of());

        assertThat(body).contains("the prepare script of the repository configuration").contains("too long to be shown here").doesNotContain("echo x");
    }

    @Test
    void localReproductionWithoutFolderAndCommitStaysAtTheRoot() {
        var failure = TestReports.failureWithEnvironment("shop", "", ENVIRONMENT);
        var base = report(T0, "sha", failure);
        var noCommit = new FailureReport(base.repoFullName(), base.repoHtmlUrl(), base.branch(), Optional.empty(), base.started(), base.traceId(), base.failures());

        var body = StatusReportRenderer.issueBody(noCommit, T0, List.of());

        assertThat(body).contains("git checkout 'main'").doesNotContain("the folder which is analysed");
    }

    @Test
    void localReproductionIsOmittedForForksAndWithoutEnvironment() {
        var withEnv = report(T0, "sha", TestReports.failureWithEnvironment("shop", "", ENVIRONMENT));

        assertThat(StatusReportRenderer.pullRequestFailureComment(withEnv, false, null, MARKER)).doesNotContain("Reproduce locally");
        assertThat(StatusReportRenderer.pullRequestFailureComment(withEnv, true, null, MARKER)).contains("Reproduce locally");
        assertThat(StatusReportRenderer.issueBody(report(T0, "boom"), T0, List.of())).doesNotContain("Reproduce locally");
    }

    @Test
    void hugeEnvironmentsAreCut() {
        var env = new java.util.TreeMap<String, String>();
        for (var i = 0; i < 500; i++) {
            env.put("VAR_" + i, "v".repeat(1_000));
        }

        var body = StatusReportRenderer.issueBody(report(T0, "sha", TestReports.failureWithEnvironment("shop", "", env)), T0, List.of());

        assertThat(body.length()).isLessThan(StatusReportRenderer.MAX_BODY_LENGTH);
        assertThat(body).contains("more variables not shown").contains("[...]");
    }

    @Test
    void failureReportsLinkTheConfigurationDocs() {
        var failure = failure("shop", "error", "log");
        var report = report(T0, "sha", failure);
        var timeoutOnly = report(T0, "sha", withKind(failure, FailureKind.TIMEOUT));

        assertThat(StatusReportRenderer.issueBody(report, T0, List.of())).contains("](" + StatusReportRenderer.CONFIG_DOCS_URL + ")");
        assertThat(StatusReportRenderer.pullRequestFailureComment(report, true, null, MARKER)).contains("](" + StatusReportRenderer.CONFIG_DOCS_URL + ")");
        assertThat(StatusReportRenderer.pullRequestFailureComment(report, false, null, MARKER)).contains("](" + StatusReportRenderer.CONFIG_DOCS_URL + ")");
        assertThat(StatusReportRenderer.issueBody(timeoutOnly, T0, List.of())).contains("](" + StatusReportRenderer.CONFIG_DOCS_URL + ")");
    }

    @Test
    void pullRequestCommentOffersAPromptForAiAgentsWithoutRepeatingTheLog() {
        var comment = StatusReportRenderer.pullRequestFailureComment(report(T0, "sha", failure("shop", "error", "unique-log-line")), true, null, MARKER);

        assertThat(comment).contains("<summary>🤖 Context and prompt for AI coding agents</summary>")
            .contains("@copilot Technolinator could not create the SBOM of this pull request.")
            .contains("Read the entire comment on this pull request, including the collapsed log excerpts");
        assertThat(comment.split("unique-log-line", -1)).hasSize(2);
        assertThat(comment.indexOf("Context and prompt")).isGreaterThan(comment.indexOf("</details>"));
    }

    @Test
    void issueOffersAPromptForAiAgentsWithoutCopilotMention() {
        var body = StatusReportRenderer.issueBody(report(T0, "sha", failure("shop", "error", "unique-log-line")), T0, List.of());

        assertThat(body).contains("Context and prompt for AI coding agents")
            .contains("Assign this issue to Copilot in the sidebar")
            .contains("Technolinator could not create the SBOM of the default branch of this repository.")
            .contains("Read the entire description of this issue")
            .doesNotContain("@copilot");
        assertThat(body.split("unique-log-line", -1)).hasSize(2);
    }

    @Test
    void noPromptForAiAgentsWhereTheyCannotHelp() {
        var failure = failure("shop", "error", "log");
        var timeoutOnly = report(T0, "sha", withKind(failure, FailureKind.TIMEOUT));

        assertThat(StatusReportRenderer.pullRequestFailureComment(report(T0, "sha", failure), false, null, MARKER)).doesNotContain("AI coding agents");
        assertThat(StatusReportRenderer.pullRequestFailureComment(timeoutOnly, true, null, MARKER)).doesNotContain("AI coding agents");
        assertThat(StatusReportRenderer.issueBody(timeoutOnly, T0, List.of())).doesNotContain("AI coding agents");
    }

    @Test
    void sizeStaysCappedWithTheAdditionalSections() {
        var report = report(T0, "abc", failure("shop", "error", "x\n".repeat(100_000)));

        assertThat(StatusReportRenderer.issueBody(report, T0, List.of("@acme/owners")).length()).isLessThan(65_536);
        assertThat(StatusReportRenderer.pullRequestFailureComment(report, true, "other\n".repeat(100_000), MARKER).length()).isLessThan(65_536);
    }

    @Test
    void partialFailureOfMultiProjectRepositoryIsSaidSo() {
        var failure = new FailureReport.ToolFailure("shop-importer", "cdxgen -o bom.json", 1, List.of(), "log", "hash",
            FailureKind.REPO_ACTIONABLE, "services/importer", null, null);
        var base = report(T0, "sha", failure);
        var partial = new FailureReport(base.repoFullName(), base.repoHtmlUrl(), base.branch(), base.commitSha(), base.started(), base.traceId(),
            base.failures(), new FailureReport.Scope(9, 1, List.of("shop-backend", "shop-frontend")));

        var issue = StatusReportRenderer.issueBody(partial, T0, List.of());
        var comment = StatusReportRenderer.pullRequestFailureComment(partial, true, null, MARKER);

        assertThat(issue).contains("could not create the SBOM of 1 of 9 projects")
            .contains("The other 8 projects were analysed successfully (`shop-backend`, `shop-frontend`), only the projects below are affected.")
            .contains("### `shop-importer`\n")
            .contains("**Module:** `services/importer`");
        assertThat(comment).contains("could not create the SBOM of 1 of 9 projects").contains("The other 8 projects were analysed successfully")
            .contains("**Module:** `services/importer`");
        assertThat(partial.errorHash()).isEqualTo(base.errorHash());
    }

    @Test
    void singleProjectAndUnknownScopeKeepTheGeneralWording() {
        var report = report(T0, "sha", failure("shop", "error", "log"));
        var allFailed = new FailureReport(report.repoFullName(), report.repoHtmlUrl(), report.branch(), report.commitSha(), report.started(),
            report.traceId(), report.failures(), new FailureReport.Scope(3, 3, List.of()));

        for (var r : List.of(report, allFailed)) {
            assertThat(StatusReportRenderer.issueBody(r, T0, List.of()))
                .contains("could not create the SBOM of this repository")
                .doesNotContain("analysed successfully")
                .doesNotContain("**Module:**");
        }
    }

    private static FailureReport.ToolFailure withKind(FailureReport.ToolFailure f, FailureKind kind) {
        return new FailureReport.ToolFailure(f.project(), f.command(), f.exitCode(), f.notes(), f.excerpt(), f.errorHash(), kind, f.location(), f.environment(), f.excludes());
    }

    @Test
    void pullRequestFailureCommentKeepsOtherContentAndEndsWithMarker() {
        var comment = StatusReportRenderer.pullRequestFailureComment(report(T0, "boom"), true, "## Vulnerabilities\nnone", MARKER);

        assertThat(comment).startsWith("<!-- technolinator:status").endsWith(MARKER)
            .contains("could not create the SBOM").contains("## Vulnerabilities\nnone");
        assertThat(PrStatusCommentService.isStatusComment(comment)).isTrue();
        assertThat(StatusMarker.parse(comment)).hasValueSatisfying(m -> assertThat(m.state()).isEqualTo(StatusMarker.State.FAILED));
    }

    @Test
    void recoveredComment() {
        var comment = StatusReportRenderer.pullRequestRecoveredComment(T0, Optional.of("0123456789abcdef"), "report", MARKER);

        assertThat(comment).contains("🎉").contains("`01234567`").contains("report").endsWith(MARKER);
        assertThat(StatusMarker.parse(comment)).hasValueSatisfying(m -> assertThat(m.state()).isEqualTo(StatusMarker.State.RECOVERED));
    }

    @Test
    void resolvedIssueBodyKeepsFailureAndIsMarkedResolved() {
        var failed = StatusReportRenderer.issueBody(report(T0, "boom"), T0, List.of());

        var resolved = StatusReportRenderer.resolvedIssueBody(failed, Instant.parse("2026-03-02T00:00:00Z"), Optional.of("abcdef123456"));

        assertThat(StatusMarker.parse(resolved)).hasValueSatisfying(m -> assertThat(m.state()).isEqualTo(StatusMarker.State.RESOLVED));
        assertThat(resolved).contains("Resolved on 2026-03-02 00:00 UTC").contains("`abcdef12`").contains("boom");
        // idempotent
        assertThat(StatusReportRenderer.resolvedIssueBody(resolved, Instant.parse("2026-03-03T00:00:00Z"), Optional.empty())).isEqualTo(resolved);
    }

    @Test
    void markResolvedChangesOnlyTheMarker() {
        var failed = StatusReportRenderer.issueBody(report(T0, "boom"), T0, List.of());

        var resolved = StatusReportRenderer.markResolved(failed);

        assertThat(resolved).isEqualTo(StatusMarker.replace(failed, new StatusMarker(StatusMarker.State.RESOLVED, T0, "sha-" + T0.getEpochSecond(), report(T0, "boom").errorHash())));
        assertThat(StatusReportRenderer.markResolved("no marker")).isEqualTo("no marker");
    }

    @Test
    void causeChangedComment() {
        var comment = StatusReportRenderer.issueCauseChangedComment(report(T0, "new problem"));

        assertThat(comment).contains("cause of the failure changed").contains("- `shop`");
    }
}
