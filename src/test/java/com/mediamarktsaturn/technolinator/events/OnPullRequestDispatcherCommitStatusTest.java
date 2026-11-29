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
import org.mockito.Mockito;

import java.io.IOException;
import java.util.Optional;

import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

/**
 * The commit status of the head commit of a pull-request tells about the vulnerabilities found.
 */
@QuarkusTest
@GitHubAppTest
@TestProfile(CustomTestProfiles.VulnerabilityThresholdHigh.class)
class OnPullRequestDispatcherCommitStatusTest {

    private static final String HEAD_SHA = "a6361dbb9f9238e858c6b5855ebe8d670a775614";
    private static final String CONTEXT = "Supply Chain Security";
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

    private void openPullRequestAnd(Verification verification) throws IOException {
        GitHubAppTesting.when()
            .payloadFromClasspath("/events/pull_request_opened.json")
            .event(GHEvent.PULL_REQUEST)
            .then()
            .github(mocks -> await().untilAsserted(() -> verification.accept(mocks.repository("heubeck/app-test"))));
    }

    @Test
    void tellsPendingAndThenTheVulnerabilitiesFailingTheThreshold() throws IOException {
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.of(Result.success(new VulnerabilitySummary(0, 2, 3, 4, 0))))));

        openPullRequestAnd(repository -> {
            var inOrder = Mockito.inOrder(repository);
            inOrder.verify(repository).createCommitStatus(eq(HEAD_SHA), eq(GHCommitState.PENDING), any(),
                eq("SBOM creation running, vulnerability status unknown"), eq(CONTEXT));
            inOrder.verify(repository).createCommitStatus(eq(HEAD_SHA), eq(GHCommitState.FAILURE), any(),
                eq("Vulnerabilities of severity high or above found: 0 critical, 2 high, 3 medium, 4 low"), eq(CONTEXT));
        });
    }

    @Test
    void tellsSuccessIfVulnerabilitiesAreBelowTheThreshold() throws IOException {
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.of(Result.success(new VulnerabilitySummary(0, 0, 3, 4, 0))))));

        openPullRequestAnd(repository -> Mockito.verify(repository).createCommitStatus(eq(HEAD_SHA), eq(GHCommitState.SUCCESS), any(),
            eq("No vulnerabilities of severity high or above (0 critical, 0 high, 3 medium, 4 low)"), eq(CONTEXT)));
    }

    @Test
    void tellsFailureWithUnknownVulnerabilitiesIfTheAnalysisFails() throws IOException {
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.of(Result.failure(new IllegalStateException("cdxgen failed"))))));

        openPullRequestAnd(repository -> Mockito.verify(repository).createCommitStatus(eq(HEAD_SHA), eq(GHCommitState.FAILURE), any(),
            eq("Analysis failed, vulnerability status unknown"), eq(CONTEXT)));
    }

    @Test
    void tellsFailureWithUnknownVulnerabilitiesIfTheAnalysisBreaks() throws IOException {
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().failure(new IllegalStateException("broken")));

        openPullRequestAnd(repository -> Mockito.verify(repository).createCommitStatus(eq(HEAD_SHA), eq(GHCommitState.FAILURE), any(),
            eq("Analysis failed, vulnerability status unknown"), eq(CONTEXT)));
    }

    @Test
    void requestsChangesIfVulnerabilitiesReachTheThreshold() throws IOException {
        var summary = new VulnerabilitySummary(0, 2, 3, 4, 0);
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.of(Result.success(summary)))));

        openPullRequestAnd(repository -> Mockito.verify(reviewer).review(any(), eq(HEAD_SHA), eq(summary), eq(VulnerabilitySummary.Severity.HIGH)));
    }

    @Test
    void asksTheReviewerToDismissIfVulnerabilitiesAreGone() throws IOException {
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.of(Result.success(VulnerabilitySummary.NONE)))));

        openPullRequestAnd(repository -> Mockito.verify(reviewer).review(any(), eq(HEAD_SHA), eq(VulnerabilitySummary.NONE), eq(VulnerabilitySummary.Severity.HIGH)));
    }

    @Test
    void doesNotReviewIfVulnerabilitiesAreUnknown() throws IOException {
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.of(Result.failure(new IllegalStateException("cdxgen failed"))))));

        openPullRequestAnd(repository -> {
            Mockito.verify(repository).createCommitStatus(eq(HEAD_SHA), eq(GHCommitState.FAILURE), any(), any(), eq(CONTEXT));
            Mockito.verifyNoInteractions(reviewer);
        });
    }

    @Test
    void doesNotReviewIfVulnerabilitiesWereNotLookedAt() throws IOException {
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.empty())));

        openPullRequestAnd(repository -> {
            Mockito.verify(repository).createCommitStatus(eq(HEAD_SHA), eq(GHCommitState.PENDING), any(), any(), eq(CONTEXT));
            Mockito.verifyNoInteractions(reviewer);
        });
    }

    @Test
    void tellsPendingAndThenTheVerdictByCheckRunsAlongsideTheCommitStatus() throws IOException {
        var checkRun = Mockito.mock(GHCheckRunBuilder.class, Mockito.RETURNS_SELF);
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.of(Result.success(new VulnerabilitySummary(0, 0, 3, 4, 0))))));

        GitHubAppTesting.given()
            .github(mocks -> Mockito.when(mocks.repository("heubeck/app-test").createCheckRun(any(), any())).thenReturn(checkRun))
            .when()
            .payloadFromClasspath("/events/pull_request_opened.json")
            .event(GHEvent.PULL_REQUEST)
            .then()
            .github(mocks -> await().untilAsserted(() -> {
                var repository = mocks.repository("heubeck/app-test");
                Mockito.verify(repository, Mockito.times(2)).createCheckRun("Supply Chain Security Gate", HEAD_SHA);
                var inOrder = Mockito.inOrder(checkRun);
                inOrder.verify(checkRun).withStatus(GHCheckRun.Status.IN_PROGRESS);
                inOrder.verify(checkRun).withStatus(GHCheckRun.Status.COMPLETED);
                inOrder.verify(checkRun).withConclusion(GHCheckRun.Conclusion.SUCCESS);
                Mockito.verify(checkRun, Mockito.times(2)).create();
            }));
    }

    @Test
    void failsTheCheckRunIfVulnerabilitiesReachTheThreshold() throws IOException {
        var checkRun = Mockito.mock(GHCheckRunBuilder.class, Mockito.RETURNS_SELF);
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.of(Result.success(new VulnerabilitySummary(1, 0, 0, 0, 0))))));

        GitHubAppTesting.given()
            .github(mocks -> Mockito.when(mocks.repository("heubeck/app-test").createCheckRun(any(), any())).thenReturn(checkRun))
            .when()
            .payloadFromClasspath("/events/pull_request_opened.json")
            .event(GHEvent.PULL_REQUEST)
            .then()
            .github(mocks -> await().untilAsserted(() -> {
                Mockito.verify(checkRun).withConclusion(GHCheckRun.Conclusion.FAILURE);
                Mockito.verify(checkRun, Mockito.never()).withConclusion(GHCheckRun.Conclusion.SUCCESS);
            }));
    }

    @Test
    void failsTheCheckRunIfTheAnalysisBreaks() throws IOException {
        var checkRun = Mockito.mock(GHCheckRunBuilder.class, Mockito.RETURNS_SELF);
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().failure(new IllegalStateException("broken")));

        GitHubAppTesting.given()
            .github(mocks -> Mockito.when(mocks.repository("heubeck/app-test").createCheckRun(any(), any())).thenReturn(checkRun))
            .when()
            .payloadFromClasspath("/events/pull_request_opened.json")
            .event(GHEvent.PULL_REQUEST)
            .then()
            .github(mocks -> await().untilAsserted(() -> Mockito.verify(checkRun).withConclusion(GHCheckRun.Conclusion.FAILURE)));
    }

    @Test
    void linksToTheCommentOfThePullRequestIfVulnerabilitiesReachTheThreshold() throws IOException {
        var checkRun = Mockito.mock(GHCheckRunBuilder.class, Mockito.RETURNS_SELF);
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.of(Result.success(new VulnerabilitySummary(1, 0, 0, 0, 0))))));

        GitHubAppTesting.given()
            .github(mocks -> Mockito.when(mocks.repository("heubeck/app-test").createCheckRun(any(), any())).thenReturn(checkRun))
            .when()
            .payloadFromClasspath("/events/pull_request_opened.json")
            .event(GHEvent.PULL_REQUEST)
            .then()
            .github(mocks -> await().untilAsserted(() -> {
                Mockito.verify(mocks.repository("heubeck/app-test")).createCommitStatus(eq(HEAD_SHA), eq(GHCommitState.FAILURE), eq(COMMENT_URL), any(), eq(CONTEXT));
                Mockito.verify(checkRun).withDetailsURL(COMMENT_URL);
            }));
    }

    @Test
    void linksToTheCommentOfThePullRequestIfTheAnalysisFails() throws IOException {
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.of(Result.failure(new IllegalStateException("cdxgen failed"))))));

        openPullRequestAnd(repository -> Mockito.verify(repository).createCommitStatus(eq(HEAD_SHA), eq(GHCommitState.FAILURE), eq(COMMENT_URL),
            eq("Analysis failed, vulnerability status unknown"), eq(CONTEXT)));
    }

    @Test
    void linksToDependencyTrackIfThereIsNoComment() throws IOException {
        Mockito.when(failureReporter.pullRequestCommentUrl(any())).thenReturn(Optional.empty());
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().failure(new IllegalStateException("broken")));

        openPullRequestAnd(repository -> Mockito.verify(repository).createCommitStatus(eq(HEAD_SHA), eq(GHCommitState.FAILURE),
            Mockito.argThat(url -> url == null || url.contains("/projects?searchText=app-test")), any(), eq(CONTEXT)));
    }

    @Test
    void linksToDependencyTrackWithoutVulnerabilitiesAtTheThreshold() throws IOException {
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.of(Result.success(new VulnerabilitySummary(0, 0, 3, 4, 0))))));

        openPullRequestAnd(repository -> {
            Mockito.verify(repository).createCommitStatus(eq(HEAD_SHA), eq(GHCommitState.SUCCESS),
                Mockito.argThat(url -> url == null || url.contains("/projects?searchText=app-test")), any(), eq(CONTEXT));
            Mockito.verify(failureReporter, Mockito.never()).pullRequestCommentUrl(any());
        });
    }

    @Test
    void tellsNothingFurtherIfVulnerabilitiesWereNotLookedAt() throws IOException {
        Mockito.when(handler.onPullRequest(any(), any()))
            .thenReturn(Uni.createFrom().item(outcome(Optional.empty())));

        openPullRequestAnd(repository -> {
            Mockito.verify(repository).createCommitStatus(eq(HEAD_SHA), eq(GHCommitState.PENDING), any(), any(), eq(CONTEXT));
            Mockito.verify(repository, Mockito.times(1)).createCommitStatus(any(), any(), any(), any(), any());
        });
    }
}
