package com.mediamarktsaturn.technolinator.events;

import com.mediamarktsaturn.technolinator.CustomTestProfiles;
import com.mediamarktsaturn.technolinator.Result;
import com.mediamarktsaturn.technolinator.handler.AnalysisOutcome;
import com.mediamarktsaturn.technolinator.handler.AnalysisProcessHandler;
import com.mediamarktsaturn.technolinator.report.FailureReporter;
import com.mediamarktsaturn.technolinator.report.PullRequestReviewer;
import com.mediamarktsaturn.technolinator.sbom.Project;
import com.mediamarktsaturn.technolinator.sbom.VulnerabilitySummary;
import io.quarkiverse.githubapp.testing.GitHubAppTest;
import io.quarkiverse.githubapp.testing.GitHubAppTesting;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.smallrye.mutiny.Uni;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHCheckRun;
import org.kohsuke.github.GHCheckRunBuilder;
import org.kohsuke.github.GHCommitState;
import org.kohsuke.github.GHEvent;
import org.kohsuke.github.HttpException;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

/**
 * The check run of the head commit of a pull-request tells about the vulnerabilities found, and replaces the commit status,
 * so the pull-request shows a single status.
 */
@QuarkusTest
@GitHubAppTest
@TestProfile(CustomTestProfiles.VulnerabilityThresholdHigh.class)
class OnPullRequestDispatcherCheckRunTest {

    private static final String HEAD_SHA = "a6361dbb9f9238e858c6b5855ebe8d670a775614";
    private static final String COMMENT_URL = "https://github.com/heubeck/app-test/pull/3#issuecomment-42";

    @InjectMock
    AnalysisProcessHandler handler;

    @InjectMock
    PullRequestReviewer reviewer;

    @InjectMock
    FailureReporter failureReporter;

    @BeforeEach
    void setup() throws IOException {
        Mockito.reset(handler);
        Mockito.when(failureReporter.pullRequestCommentUrl(any())).thenReturn(Optional.of(COMMENT_URL));
    }

    private static AnalysisOutcome outcome(Optional<Result<VulnerabilitySummary>> vulnerabilities) {
        return new AnalysisOutcome(Result.success(Project.none()), vulnerabilities);
    }

    @FunctionalInterface
    private interface Verification {
        void accept(org.kohsuke.github.GHRepository repository) throws Exception;
    }

    private void openPullRequestAnd(GHCheckRunBuilder checkRun, Verification verification) throws IOException {
        GitHubAppTesting.given()
            .github(mocks -> Mockito.when(mocks.repository("heubeck/app-test").createCheckRun(any(), any())).thenReturn(checkRun))
            .when()
            .payloadFromClasspath("/events/pull_request_opened.json")
            .event(GHEvent.PULL_REQUEST)
            .then()
            .github(mocks -> await().untilAsserted(() -> verification.accept(mocks.repository("heubeck/app-test"))));
    }

    private static void verifyNoCommitStatus(org.kohsuke.github.GHRepository repository) throws IOException {
        Mockito.verify(repository, Mockito.never()).createCommitStatus(any(), any(), any(), any(), any());
    }

    @Test
    void tellsPendingAndThenTheVerdictByCheckRunsInsteadOfTheCommitStatus() throws IOException {
        var checkRun = Mockito.mock(GHCheckRunBuilder.class, Mockito.RETURNS_SELF);
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.of(Result.success(new VulnerabilitySummary(0, 0, 3, 4, 0))))));

        openPullRequestAnd(checkRun, repository -> {
            Mockito.verify(repository, Mockito.times(2)).createCheckRun("Supply Chain Security Gate", HEAD_SHA);
            var inOrder = Mockito.inOrder(checkRun);
            inOrder.verify(checkRun).withStatus(GHCheckRun.Status.IN_PROGRESS);
            inOrder.verify(checkRun).withStatus(GHCheckRun.Status.COMPLETED);
            inOrder.verify(checkRun).withConclusion(GHCheckRun.Conclusion.SUCCESS);
            Mockito.verify(checkRun, Mockito.times(2)).create();
            verifyNoCommitStatus(repository);
        });
    }

    @Test
    void failsTheCheckRunIfVulnerabilitiesReachTheThreshold() throws IOException {
        var checkRun = Mockito.mock(GHCheckRunBuilder.class, Mockito.RETURNS_SELF);
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.of(Result.success(new VulnerabilitySummary(1, 0, 0, 0, 0))))));

        openPullRequestAnd(checkRun, repository -> {
            Mockito.verify(checkRun).withConclusion(GHCheckRun.Conclusion.FAILURE);
            Mockito.verify(checkRun, Mockito.never()).withConclusion(GHCheckRun.Conclusion.SUCCESS);
            verifyNoCommitStatus(repository);
        });
    }

    @Test
    void failsTheCheckRunIfTheAnalysisBreaks() throws IOException {
        var checkRun = Mockito.mock(GHCheckRunBuilder.class, Mockito.RETURNS_SELF);
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().failure(new IllegalStateException("broken")));

        openPullRequestAnd(checkRun, repository -> {
            Mockito.verify(checkRun).withConclusion(GHCheckRun.Conclusion.FAILURE);
            verifyNoCommitStatus(repository);
        });
    }

    @Test
    void linksToTheCommentOfThePullRequestIfVulnerabilitiesReachTheThreshold() throws IOException {
        var checkRun = Mockito.mock(GHCheckRunBuilder.class, Mockito.RETURNS_SELF);
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.of(Result.success(new VulnerabilitySummary(1, 0, 0, 0, 0))))));

        openPullRequestAnd(checkRun, repository -> Mockito.verify(checkRun).withDetailsURL(COMMENT_URL));
    }

    @Test
    void linksToTheCommentOfThePullRequestIfTheAnalysisBreaks() throws IOException {
        var checkRun = Mockito.mock(GHCheckRunBuilder.class, Mockito.RETURNS_SELF);
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().failure(new IllegalStateException("broken")));

        openPullRequestAnd(checkRun, repository -> Mockito.verify(checkRun).withDetailsURL(COMMENT_URL));
    }

    @Test
    void linksToTheCommentOfThePullRequestIfTheSbomCreationFails() throws IOException {
        var checkRun = Mockito.mock(GHCheckRunBuilder.class, Mockito.RETURNS_SELF);
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.of(Result.failure(new IllegalStateException("cdxgen failed"))))));

        openPullRequestAnd(checkRun, repository -> {
            Mockito.verify(checkRun).withConclusion(GHCheckRun.Conclusion.FAILURE);
            Mockito.verify(checkRun).withDetailsURL(COMMENT_URL);
        });
    }

    @Test
    void doesNotLinkToDependencyTrackIfTheAnalysisBreaksWithoutComment() throws IOException {
        var checkRun = Mockito.mock(GHCheckRunBuilder.class, Mockito.RETURNS_SELF);
        Mockito.when(failureReporter.pullRequestCommentUrl(any())).thenReturn(Optional.empty());
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().failure(new IllegalStateException("broken")));

        openPullRequestAnd(checkRun, repository -> {
            Mockito.verify(checkRun).withConclusion(GHCheckRun.Conclusion.FAILURE);
            // only the pending check run links to Dependency-Track
            Mockito.verify(checkRun, Mockito.times(1)).withDetailsURL(any());
        });
    }

    @Test
    void writesTheCommitStatusInsteadIfTheCheckRunIsNotPermitted() throws IOException {
        var checkRun = Mockito.mock(GHCheckRunBuilder.class, Mockito.RETURNS_SELF);
        Mockito.when(checkRun.create()).thenThrow(forbidden("Resource not accessible by integration"));
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.of(Result.success(new VulnerabilitySummary(1, 0, 0, 0, 0))))));

        openPullRequestAnd(checkRun, repository -> {
            var inOrder = Mockito.inOrder(repository);
            inOrder.verify(repository).createCommitStatus(eq(HEAD_SHA), eq(GHCommitState.PENDING), any(), any(), eq("Supply Chain Security"));
            inOrder.verify(repository).createCommitStatus(eq(HEAD_SHA), eq(GHCommitState.FAILURE), eq(COMMENT_URL), any(), eq("Supply Chain Security"));
        });
    }

    @Test
    void writesNoCommitStatusIfTheCheckRunFailsOtherwise() throws IOException {
        var checkRun = Mockito.mock(GHCheckRunBuilder.class, Mockito.RETURNS_SELF);
        Mockito.when(checkRun.create()).thenThrow(new HttpException("Server Error", 500, "Server Error", "https://api.github.com"));
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.of(Result.success(new VulnerabilitySummary(1, 0, 0, 0, 0))))));

        openPullRequestAnd(checkRun, repository -> {
            Mockito.verify(checkRun, Mockito.times(2)).create();
            verifyNoCommitStatus(repository);
        });
    }

    @Test
    void tellsPermissionsDeniedFromOtherFailures() {
        assertThat(OnPullRequestDispatcher.isPermissionDenied(new UncheckedIOException(forbidden("Resource not accessible by integration")))).isTrue();
        assertThat(OnPullRequestDispatcher.isPermissionDenied(forbidden("API rate limit exceeded for installation"))).isFalse();
        assertThat(OnPullRequestDispatcher.isPermissionDenied(new HttpException("Not Found", 404, "Not Found", "https://api.github.com"))).isFalse();
        assertThat(OnPullRequestDispatcher.isPermissionDenied(new IllegalStateException("broken"))).isFalse();
    }

    private static HttpException forbidden(String message) {
        return new HttpException("{\"message\":\"" + message + "\"}", 403, "Forbidden", "https://api.github.com/repos/heubeck/app-test/check-runs");
    }
}
