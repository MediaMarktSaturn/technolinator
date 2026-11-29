package com.mediamarktsaturn.technolinator.events;

import com.mediamarktsaturn.technolinator.Command;
import com.mediamarktsaturn.technolinator.ConfigBuilder;
import com.mediamarktsaturn.technolinator.Result;
import com.mediamarktsaturn.technolinator.TestUtil;
import com.mediamarktsaturn.technolinator.git.BranchAnalysisConfig;
import com.mediamarktsaturn.technolinator.git.TechnolinatorConfig;
import com.mediamarktsaturn.technolinator.handler.AnalysisOutcome;
import com.mediamarktsaturn.technolinator.handler.AnalysisProcessHandler;
import com.mediamarktsaturn.technolinator.sbom.DependencyTrackClientHttpException;
import com.mediamarktsaturn.technolinator.sbom.Project;
import com.mediamarktsaturn.technolinator.status.CommitStatusMetricsUpdater;
import io.quarkiverse.githubapp.testing.GitHubAppTest;
import io.quarkiverse.githubapp.testing.GitHubAppTesting;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;
import io.smallrye.mutiny.Uni;
import org.hamcrest.CoreMatchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHCheckRun;
import org.kohsuke.github.GHCommitState;
import org.kohsuke.github.GHCommitStatus;
import org.kohsuke.github.GHEvent;
import org.kohsuke.github.GHException;
import org.kohsuke.github.GHRepository;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatcher;
import org.mockito.Mockito;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import static com.mediamarktsaturn.technolinator.TestUtil.url;
import static com.mediamarktsaturn.technolinator.events.DispatcherBase.CONFIG_FILE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;

@QuarkusTest
@GitHubAppTest
class OnPushDispatcherTest {

    @InjectMock
    AnalysisProcessHandler handler;

    @BeforeEach
    void setup() {
        Mockito.reset(handler);
    }

    @Test
    void testOnPushToDefaultBranch() throws IOException {
        // When
        GitHubAppTesting.when()
            .payloadFromClasspath("/events/push_to_default_branch.json")
            .event(GHEvent.PUSH);

        // Then
        await().untilAsserted(() -> Mockito.verify(handler)
            .onPush(argThat(matches("https://github.com/heubeck/app-test", "refs/heads/main", "main", null)), any()));

        RestAssured.get("/q/metrics")
            .then()
            .statusCode(200)
            .body(CoreMatchers.containsString("""
                repo_analysis_current_count{kind="push",repo="app-test"} 0.0
                """));
    }

    @Test
    void testConfigProjectName() throws IOException {
        // Given
        var config = ConfigBuilder.create().project(new TechnolinatorConfig.ProjectConfig("overriddenName")).build();
        Mockito.when(handler.onPush(any(), any())).thenReturn(Uni.createFrom().item(AnalysisOutcome.withoutVulnerabilities(Result.success(Project.none()))));

        // When
        GitHubAppTesting.given()
            .github(mocks -> mocks.configFile(CONFIG_FILE).fromClasspath("/configs/project_name_override.yml"))
            .when()
            .payloadFromClasspath("/events/push_to_default_branch.json")
            .event(GHEvent.PUSH);

        // Then
        await().untilAsserted(() -> Mockito.verify(handler).onPush(argThat(matches("https://github.com/heubeck/app-test", "refs/heads/main", "main", config)), any()));
    }

    @Test
    void testConfigDisabled() throws IOException {
        // When
        GitHubAppTesting.given()
            .github(mocks -> mocks.configFile(CONFIG_FILE).fromClasspath("/configs/disabled.yml"))
            .when()
            .payloadFromClasspath("/events/push_to_default_branch.json")
            .event(GHEvent.PUSH);

        // Then
        await().untilAsserted(() -> Mockito.verifyNoInteractions(handler));
    }

    @Test
    void testConfigAllOptions() throws IOException {
        // Given
        var config = ConfigBuilder.create()
            .enable(true)
            .project(new TechnolinatorConfig.ProjectConfig("awesomeProject"))
            .analysis(new TechnolinatorConfig.AnalysisConfig("projectLocation", true, true, true, true, null))
            .build();

        // When
        GitHubAppTesting.given()
            .github(mocks -> mocks.configFile(CONFIG_FILE).fromClasspath("/configs/full_blown.yml"))
            .when()
            .payloadFromClasspath("/events/push_to_default_branch.json")
            .event(GHEvent.PUSH);

        // Then
        await().untilAsserted(() -> Mockito.verify(handler).onPush(argThat(matches("https://github.com/heubeck/app-test", "refs/heads/main", "main", config)), any()));
    }

    @Test
    void testEligibilityOfBranchesToAnalyze() {
        // Given
        var dispatcher = new OnPushDispatcher();
        dispatcher.enabledRepos = List.of();
        dispatcher.branches = new BranchAnalysisConfig("release/.*", false, false);
        var repository = Mockito.mock(GHRepository.class);
        Mockito.when(repository.getName()).thenReturn("app");
        Mockito.when(repository.getDefaultBranch()).thenReturn("main");

        // When && Then
        assertThat(dispatcher.eligibility(new PushEvent(repository, "refs/heads/main", "sha", Optional.empty())))
            .isEqualTo(DispatcherBase.MetricStatusRepo.ELIGIBLE_FOR_ANALYSIS);
        assertThat(dispatcher.eligibility(new PushEvent(repository, "refs/heads/release/1.0", "sha", Optional.empty())))
            .isEqualTo(DispatcherBase.MetricStatusRepo.ELIGIBLE_FOR_ANALYSIS);
        assertThat(dispatcher.eligibility(new PushEvent(repository, "refs/heads/feature/x", "sha", Optional.empty())))
            .isEqualTo(DispatcherBase.MetricStatusRepo.NON_DEFAULT_BRANCH);
        // tags are no branches, whatever their names
        assertThat(dispatcher.eligibility(new PushEvent(repository, "refs/tags/release/1.0", "sha", Optional.empty())))
            .isEqualTo(DispatcherBase.MetricStatusRepo.NON_DEFAULT_BRANCH);
    }

    @Test
    void testOtherBranchesAreIgnoredByDefault() {
        var dispatcher = new OnPushDispatcher();
        dispatcher.enabledRepos = List.of();
        var repository = Mockito.mock(GHRepository.class);
        Mockito.when(repository.getName()).thenReturn("app");
        Mockito.when(repository.getDefaultBranch()).thenReturn("main");

        assertThat(dispatcher.eligibility(new PushEvent(repository, "refs/heads/release/1.0", "sha", Optional.empty())))
            .isEqualTo(DispatcherBase.MetricStatusRepo.NON_DEFAULT_BRANCH);
    }

    @Test
    void testRepoEnabledConfig_noRestriction() {
        // Given
        var cur = new OnPushDispatcher();
        cur.enabledRepos = List.of();

        // When && Then
        assertThat(cur.isEnabledByConfig("technolinator")).isTrue();
    }

    @Test
    void testRepoEnabledConfig_restriction() {
        // Given
        var cur = new OnPushDispatcher();
        cur.enabledRepos = List.of(" technolinator ", "", " analyzeMe");

        // When && Then
        assertThat(cur.isEnabledByConfig("technolinator")).isTrue();
        assertThat(cur.isEnabledByConfig("fluggegecheimen")).isFalse();
    }

    @Test
    void testOnPush_errorDuringDtrackScan() {
        OnPushDispatcher onPushDispatcher = Mockito.spy(OnPushDispatcher.class);
        Mockito.doReturn(Uni.createFrom().item(GHCommitStatus::new)).when(onPushDispatcher).createGHCommitStatus(any(), any(), any(), any(), any(), any());
        Result.Failure<Project> failure = new Result.Failure<>(new DependencyTrackClientHttpException(503, "this is just a test"));
        Command.Metadata metadata = new Command.Metadata("git-ref-1", "repo-name-1", "trace-id-1", Optional.of("commit-sha-1"));

        onPushDispatcher.reportAnalysisResult(failure, new GHRepository(), Optional.of("sha-1"), metadata);

        ArgumentCaptor<String> descriptionArgumentMatcher = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<GHCommitState> statusArgumentMatcher = ArgumentCaptor.forClass(GHCommitState.class);
        Mockito.verify(onPushDispatcher).createGHCommitStatus(any(), any(), statusArgumentMatcher.capture(), any(), descriptionArgumentMatcher.capture(), any());
        assertThat(descriptionArgumentMatcher.getValue()).isEqualTo("SBOM creation failed: Dependency Track Server Http Status 503: this is just a test");
        assertThat(statusArgumentMatcher.getValue()).isEqualTo(GHCommitState.ERROR);
    }

    @Test
    void testFailedAnalysisLinksTheStatusIssue() {
        OnPushDispatcher onPushDispatcher = Mockito.spy(OnPushDispatcher.class);
        Mockito.doReturn(Uni.createFrom().item(GHCommitStatus::new)).when(onPushDispatcher).createGHCommitStatus(any(), any(), any(), any(), any(), any());
        Result.Failure<Project> failure = new Result.Failure<>(new IllegalStateException("cdxgen failed"));
        Command.Metadata metadata = new Command.Metadata("git-ref-1", "repo-name-1", "trace-id-1", Optional.of("commit-sha-1"));
        var issueUrl = Optional.of("https://github.com/acme/shop/issues/42");

        TestUtil.await(onPushDispatcher.reportAnalysisResult(failure, new GHRepository(), Optional.of("sha-1"), metadata, true, issueUrl));
        TestUtil.await(onPushDispatcher.reportFailure(new GHRepository(), Optional.of("sha-1"), new io.smallrye.mutiny.TimeoutException(), issueUrl, metadata));

        Mockito.verify(onPushDispatcher).createGHCommitStatus(Mockito.eq("sha-1"), any(), Mockito.eq(GHCommitState.ERROR),
            Mockito.eq("https://github.com/acme/shop/issues/42"), Mockito.eq("SBOM creation failed"), any());
        Mockito.verify(onPushDispatcher).createGHCommitStatus(Mockito.eq("sha-1"), any(), Mockito.eq(GHCommitState.FAILURE),
            Mockito.eq("https://github.com/acme/shop/issues/42"), Mockito.eq("SBOM analysis timed out"), any());
    }

    @Test
    void testSuccessfulAnalysisLinksDependencyTrackEvenWithStatusIssue() {
        var tracking = trackingDispatcher(true);
        var metadata = new Command.Metadata("git-ref-1", "repo-name-1", "trace-id-1", Optional.of("sha-1"));

        TestUtil.await(tracking.dispatcher().reportAnalysisResult(
            Result.success(Project.available("http://dtrack/projects/1", "1", Optional.empty())), tracking.repository(), Optional.of("sha-1"), metadata,
            true, Optional.of("https://github.com/acme/shop/issues/42")));

        Mockito.verify(tracking.dispatcher()).createGHCommitStatus(Mockito.eq("sha-1"), any(), Mockito.eq(GHCommitState.SUCCESS), Mockito.eq("http://dtrack/projects/1"), Mockito.eq("SBOM available"), any());
    }

    @Test
    void testOnPush_withoutCommitStillProvidesMetricStatus() {
        var dispatcher = new OnPushDispatcher();
        var metadata = new Command.Metadata("git-ref-1", "repo-name-1", "trace-id-1", Optional.empty());

        var result = TestUtil.await(dispatcher.reportAnalysisResult(Result.success(Project.none()), new GHRepository(), Optional.empty(), metadata));

        assertThat(result).isNotNull();
        assertThat(result.commitStatus()).isNull();
        assertThat(result.metricStatus()).isEqualTo(DispatcherBase.MetricStatusAnalysis.NONE);
    }

    @Test
    void testDisabledCommitStatusWriteCompletes() {
        var dispatcher = new OnPushDispatcher();
        dispatcher.enabledCommitStatusWrite = false;
        var metadata = new Command.Metadata("git-ref-1", "repo-name-1", "trace-id-1", Optional.of("sha-1"));

        var result = TestUtil.await(dispatcher.reportAnalysisResult(
            Result.success(Project.available("http://dtrack/projects/1", "1", Optional.empty())), new GHRepository(), Optional.of("sha-1"), metadata));

        assertThat(result.commitStatus()).isNull();
        assertThat(result.metricStatus()).isEqualTo(DispatcherBase.MetricStatusAnalysis.OK);
    }

    @Test
    void testSuccessfulAnalysisTracksDependencyTrackMetrics() {
        var tracking = trackingDispatcher(true);
        var metadata = new Command.Metadata("git-ref-1", "repo-name-1", "trace-id-1", Optional.of("sha-1"));

        TestUtil.await(tracking.dispatcher().reportAnalysisResult(
            Result.success(Project.available("http://dtrack/projects/1", "1", Optional.empty())), tracking.repository(), Optional.of("sha-1"), metadata));

        Mockito.verify(tracking.updater()).track(new CommitStatusMetricsUpdater.Target("acme/shop", "sha-1", "http://dtrack/projects/1", "SBOM available", List.of("1")));
    }

    @Test
    void testSeveralProjectsTrackDependencyTrackMetrics() {
        var tracking = trackingDispatcher(true);
        var metadata = new Command.Metadata("git-ref-1", "repo-name-1", "trace-id-1", Optional.of("sha-1"));

        TestUtil.await(tracking.dispatcher().reportAnalysisResult(
            Result.success(Project.list("http://dtrack/projects?searchText=shop", List.of("1", "2"))), tracking.repository(), Optional.of("sha-1"), metadata));

        Mockito.verify(tracking.updater()).track(new CommitStatusMetricsUpdater.Target("acme/shop", "sha-1", "http://dtrack/projects?searchText=shop", "SBOMs available", List.of("1", "2")));
    }

    @Test
    void testNoTrackingWithoutSbom() {
        var tracking = trackingDispatcher(true);
        var metadata = new Command.Metadata("git-ref-1", "repo-name-1", "trace-id-1", Optional.of("sha-1"));

        TestUtil.await(tracking.dispatcher().reportAnalysisResult(Result.success(Project.none()), tracking.repository(), Optional.of("sha-1"), metadata));
        TestUtil.await(tracking.dispatcher().reportAnalysisResult(
            new Result.Failure<>(new DependencyTrackClientHttpException(503, "down")), tracking.repository(), Optional.of("sha-1"), metadata));

        Mockito.verifyNoInteractions(tracking.updater());
    }

    @Test
    void testStatusOfOtherBranchesIsWrittenWithoutTrackingMetrics() {
        var tracking = trackingDispatcher(true);
        var metadata = new Command.Metadata("git-ref-1", "repo-name-1", "trace-id-1", Optional.of("sha-1"));

        TestUtil.await(tracking.dispatcher().reportAnalysisResult(
            Result.success(Project.available("http://dtrack/projects/1", "1", Optional.empty())), tracking.repository(), Optional.of("sha-1"), metadata, false, Optional.empty()));

        Mockito.verify(tracking.dispatcher()).createGHCommitStatus(Mockito.eq("sha-1"), any(), Mockito.eq(GHCommitState.SUCCESS), Mockito.eq("http://dtrack/projects/1"), Mockito.eq("SBOM available"), any());
        Mockito.verifyNoInteractions(tracking.updater());
    }

    @Test
    void testPushOfOtherBranchKeepsTheVerdictOfAPullRequest() {
        var dispatcher = new OnPushDispatcher();
        dispatcher.enabledCommitStatusWrite = true;
        var metadata = new Command.Metadata("git-ref-1", "repo-name-1", "trace-id-1", Optional.of("sha-1"));
        var commit = Optional.of("sha-1");

        var verdict = withLatestStatus("Vulnerabilities of severity high or above found: 1 critical, 0 high, 0 medium, 0 low");
        assertThat(TestUtil.await(dispatcher.statusCommit(verdict, commit, false, metadata))).isEmpty();
        // the default branch is not the head of a pull-request
        assertThat(TestUtil.await(dispatcher.statusCommit(verdict, commit, true, metadata))).isEqualTo(commit);

        for (var overridable : List.of("SBOM creation running, vulnerability status unknown", "SBOM available", "SBOM creation failed")) {
            assertThat(TestUtil.await(dispatcher.statusCommit(withLatestStatus(overridable), commit, false, metadata))).isEqualTo(commit);
        }

        var failing = Mockito.mock(GHRepository.class);
        Mockito.when(failing.listCommitStatuses("sha-1")).thenThrow(new IllegalStateException("GitHub down"));
        assertThat(TestUtil.await(dispatcher.statusCommit(failing, commit, false, metadata))).isEqualTo(commit);
    }

    @Test
    void testPushOfOtherBranchAddsNoStatusNextToTheCheckRunOfAPullRequest() {
        var dispatcher = new OnPushDispatcher();
        dispatcher.enabledCommitStatusWrite = true;
        dispatcher.checkRunWrite = true;
        var metadata = new Command.Metadata("git-ref-1", "repo-name-1", "trace-id-1", Optional.of("sha-1"));
        var commit = Optional.of("sha-1");

        var checked = withCheckRuns(withLatestStatus("SBOM available"), "ci/build", "Supply Chain Security Gate");
        assertThat(TestUtil.await(dispatcher.statusCommit(checked, commit, false, metadata))).isEmpty();
        // the default branch, or a push which wrote a pending status already, always gets its status
        assertThat(TestUtil.await(dispatcher.statusCommit(checked, commit, true, metadata))).isEqualTo(commit);

        var unchecked = withCheckRuns(withLatestStatus("SBOM available"), "ci/build");
        assertThat(TestUtil.await(dispatcher.statusCommit(unchecked, commit, false, metadata))).isEqualTo(commit);

        // check runs not readable, e.g. without permission, then the pull-request tells by the commit status
        var denied = withLatestStatus("Vulnerabilities of severity high or above found: 1 critical, 0 high, 0 medium, 0 low");
        Mockito.when(denied.getCheckRuns(any(), any())).thenThrow(new GHException("Resource not accessible by integration"));
        assertThat(TestUtil.await(dispatcher.statusCommit(denied, commit, false, metadata))).isEmpty();
        var deniedWithoutVerdict = withLatestStatus("SBOM available");
        Mockito.when(deniedWithoutVerdict.getCheckRuns(any(), any())).thenThrow(new GHException("Resource not accessible by integration"));
        assertThat(TestUtil.await(dispatcher.statusCommit(deniedWithoutVerdict, commit, false, metadata))).isEqualTo(commit);

        // check runs switched off, pull-requests don't write them
        dispatcher.checkRunWrite = false;
        assertThat(TestUtil.await(dispatcher.statusCommit(checked, commit, false, metadata))).isEqualTo(commit);
    }

    @SuppressWarnings("unchecked")
    private static GHRepository withCheckRuns(GHRepository repository, String... names) {
        var checkRuns = java.util.Arrays.stream(names).map(name -> {
            var checkRun = Mockito.mock(GHCheckRun.class);
            Mockito.when(checkRun.getName()).thenReturn(name);
            return checkRun;
        }).toList();
        var iterable = Mockito.mock(org.kohsuke.github.PagedIterable.class);
        Mockito.when(iterable.iterator()).thenAnswer(invocation -> {
            var iterator = Mockito.mock(org.kohsuke.github.PagedIterator.class);
            var remaining = new java.util.ArrayDeque<>(checkRuns);
            Mockito.when(iterator.hasNext()).thenAnswer(i -> !remaining.isEmpty());
            Mockito.when(iterator.next()).thenAnswer(i -> remaining.poll());
            return iterator;
        });
        Mockito.when(repository.getCheckRuns(Mockito.eq("sha-1"), any())).thenReturn(iterable);
        return repository;
    }

    @Test
    void testVerdictsOfPullRequests() {
        assertThat(VulnerabilityCommitStatus.isVerdict(VulnerabilityCommitStatus.pending().description())).isFalse();
        assertThat(VulnerabilityCommitStatus.isVerdict(VulnerabilityCommitStatus.failed(new IllegalStateException()).description())).isTrue();
        assertThat(VulnerabilityCommitStatus.isVerdict(VulnerabilityCommitStatus.failed(new io.smallrye.mutiny.TimeoutException()).description())).isTrue();
        assertThat(VulnerabilityCommitStatus.isVerdict(VulnerabilityCommitStatus.of(
            Result.success(com.mediamarktsaturn.technolinator.sbom.VulnerabilitySummary.NONE),
            com.mediamarktsaturn.technolinator.sbom.VulnerabilitySummary.Severity.HIGH).description())).isTrue();
        assertThat(VulnerabilityCommitStatus.isVerdict("SBOM available, risk score 42, vulnerabilities: 1 critical, 2 high, 3 medium, 4 low")).isFalse();
        assertThat(VulnerabilityCommitStatus.isVerdict(null)).isFalse();
    }

    @SuppressWarnings("unchecked")
    private static GHRepository withLatestStatus(String description) {
        var repository = Mockito.mock(GHRepository.class);
        var other = Mockito.mock(GHCommitStatus.class);
        Mockito.when(other.getContext()).thenReturn("ci/build");
        var status = Mockito.mock(GHCommitStatus.class);
        Mockito.when(status.getContext()).thenReturn("Supply Chain Security");
        Mockito.when(status.getDescription()).thenReturn(description);
        var iterable = Mockito.mock(org.kohsuke.github.PagedIterable.class);
        var iterator = Mockito.mock(org.kohsuke.github.PagedIterator.class);
        Mockito.when(repository.listCommitStatuses("sha-1")).thenReturn(iterable);
        Mockito.when(iterable.iterator()).thenReturn(iterator);
        var remaining = new java.util.ArrayDeque<>(List.of(other, status));
        Mockito.when(iterator.hasNext()).thenAnswer(invocation -> !remaining.isEmpty());
        Mockito.when(iterator.next()).thenAnswer(invocation -> remaining.poll());
        return repository;
    }

    @Test
    void testNoTrackingWithoutCommitStatusWrite() {
        var tracking = trackingDispatcher(false);
        var metadata = new Command.Metadata("git-ref-1", "repo-name-1", "trace-id-1", Optional.of("sha-1"));

        TestUtil.await(tracking.dispatcher().reportAnalysisResult(
            Result.success(Project.available("http://dtrack/projects/1", "1", Optional.empty())), tracking.repository(), Optional.of("sha-1"), metadata));

        Mockito.verifyNoInteractions(tracking.updater());
    }

    private record Tracking(OnPushDispatcher dispatcher, CommitStatusMetricsUpdater updater, GHRepository repository) {
    }

    private static Tracking trackingDispatcher(boolean commitStatusWrite) {
        var dispatcher = Mockito.spy(new OnPushDispatcher());
        dispatcher.enabledCommitStatusWrite = commitStatusWrite;
        dispatcher.metricsUpdater = Mockito.mock(CommitStatusMetricsUpdater.class);
        Mockito.doReturn(Uni.createFrom().nullItem()).when(dispatcher).createGHCommitStatus(any(), any(), any(), any(), any(), any());
        var repository = Mockito.mock(GHRepository.class);
        Mockito.when(repository.getFullName()).thenReturn("acme/shop");
        return new Tracking(dispatcher, dispatcher.metricsUpdater, repository);
    }

    static ArgumentMatcher<PushEvent> matches(String repoUrl, String pushRef, String defaultBranch, TechnolinatorConfig config) {
        return got ->
            got.repoUrl().sameFile(url(repoUrl))
                && got.ref().equals(pushRef)
                && got.defaultBranch().equals(defaultBranch)
                && got.config().equals(Optional.ofNullable(config));
    }
}
