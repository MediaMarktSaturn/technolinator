package com.mediamarktsaturn.technolinator.report;

import com.mediamarktsaturn.technolinator.sbom.VulnerabilitySummary;
import com.mediamarktsaturn.technolinator.sbom.VulnerabilitySummary.Severity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHPullRequest;
import org.kohsuke.github.GHPullRequestReview;
import org.kohsuke.github.GHPullRequestReviewBuilder;
import org.kohsuke.github.GHPullRequestReviewEvent;
import org.kohsuke.github.GHPullRequestReviewState;
import org.kohsuke.github.GHUser;
import org.kohsuke.github.PagedIterable;
import org.kohsuke.github.PagedIterator;
import org.mockito.Mockito;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PullRequestReviewerTest {

    private static final String BOT = "technolinator[bot]";
    private static final VulnerabilitySummary FINDINGS = new VulnerabilitySummary(0, 2, 3, 4, 0);

    private final GHPullRequest pullRequest = mock(GHPullRequest.class);
    private final GHPullRequestReviewBuilder builder = mock(GHPullRequestReviewBuilder.class, Mockito.RETURNS_SELF);
    private PullRequestReviewer reviewer;

    @BeforeEach
    void setUp() throws IOException {
        var bot = mock(BotIdentity.class);
        when(bot.login()).thenReturn(Optional.of(BOT));
        reviewer = Mockito.spy(new PullRequestReviewer(bot, mock(io.quarkiverse.githubapp.GitHubClientProvider.class), mock(io.quarkiverse.githubapp.InstallationTokenProvider.class)));
        Mockito.doNothing().when(reviewer).updateBody(any(), any(), anyString());
        when(pullRequest.createReview()).thenReturn(builder);
        when(pullRequest.getHtmlUrl()).thenReturn(java.net.URI.create("https://github.com/acme/shop/pull/1").toURL());
        reviews();
    }

    @SuppressWarnings("unchecked")
    private void reviews(GHPullRequestReview... reviews) {
        var iterable = mock(PagedIterable.class);
        var iterator = mock(PagedIterator.class);
        when(pullRequest.listReviews()).thenReturn(iterable);
        when(iterable.iterator()).thenReturn(iterator);
        var remaining = new ArrayDeque<>(Arrays.asList(reviews));
        when(iterator.hasNext()).thenAnswer(invocation -> !remaining.isEmpty());
        when(iterator.next()).thenAnswer(invocation -> remaining.poll());
    }

    private static GHPullRequestReview review(GHPullRequestReviewState state, String body, String author) throws IOException {
        var review = mock(GHPullRequestReview.class);
        var user = mock(GHUser.class);
        when(user.getLogin()).thenReturn(author);
        when(review.getUser()).thenReturn(user);
        when(review.getState()).thenReturn(state);
        when(review.getBody()).thenReturn(body);
        return review;
    }

    private static GHPullRequestReview ownReview(VulnerabilitySummary summary) throws IOException {
        return review(GHPullRequestReviewState.CHANGES_REQUESTED, PullRequestReviewer.body(summary, Severity.HIGH), BOT);
    }

    @Test
    void requestsChangesForVulnerabilitiesAtTheThreshold() throws IOException {
        var action = reviewer.review(pullRequest, "c0ffee", FINDINGS, Severity.HIGH);

        assertThat(action).isEqualTo(PullRequestReviewer.Action.REQUESTED_CHANGES);
        verify(builder).body(PullRequestReviewer.body(FINDINGS, Severity.HIGH));
        verify(builder).event(GHPullRequestReviewEvent.REQUEST_CHANGES);
        verify(builder).commitId("c0ffee");
        verify(builder).create();
        assertThat(PullRequestReviewer.body(FINDINGS, Severity.HIGH))
            .contains("severity high or above: 0 critical, 2 high, 3 medium, 4 low")
            .endsWith(PullRequestReviewer.MARKER);
    }

    @Test
    void requestsChangesForVulnerabilitiesAboveTheThreshold() throws IOException {
        var action = reviewer.review(pullRequest, null, new VulnerabilitySummary(1, 0, 0, 0, 0), Severity.MEDIUM);

        assertThat(action).isEqualTo(PullRequestReviewer.Action.REQUESTED_CHANGES);
        verify(builder, never()).commitId(anyString());
    }

    @Test
    void doesNothingWithoutVulnerabilitiesAtTheThreshold() throws IOException {
        var action = reviewer.review(pullRequest, "c0ffee", new VulnerabilitySummary(0, 0, 3, 4, 5), Severity.HIGH);

        assertThat(action).isEqualTo(PullRequestReviewer.Action.NONE);
        verify(pullRequest, never()).createReview();
    }

    @Test
    void keepsTheReviewTellingTheSameNumbers() throws IOException {
        var own = ownReview(FINDINGS);
        reviews(own);

        var action = reviewer.review(pullRequest, "c0ffee", FINDINGS, Severity.HIGH);

        assertThat(action).isEqualTo(PullRequestReviewer.Action.KEPT);
        verify(own, never()).dismiss(anyString());
        verify(pullRequest, never()).createReview();
    }

    @Test
    void replacesTheReviewTellingOtherNumbers() throws IOException {
        var own = ownReview(new VulnerabilitySummary(0, 1, 0, 0, 0));
        reviews(own);

        var action = reviewer.review(pullRequest, "c0ffee", FINDINGS, Severity.HIGH);

        assertThat(action).isEqualTo(PullRequestReviewer.Action.REQUESTED_CHANGES);
        verify(own).dismiss(anyString());
        verify(builder).create();
    }

    @Test
    void dismissesTheReviewOnceTheVulnerabilitiesAreGone() throws IOException {
        var own = ownReview(FINDINGS);
        reviews(own);

        var action = reviewer.review(pullRequest, "c0ffee", VulnerabilitySummary.NONE, Severity.HIGH);

        assertThat(action).isEqualTo(PullRequestReviewer.Action.DISMISSED);
        verify(own).dismiss(any());
        verify(pullRequest, never()).createReview();
        verify(reviewer).updateBody(pullRequest, own, PullRequestReviewer.resolvedBody(own.getBody(), Severity.HIGH));
    }

    @Test
    void strikesThroughTheStatusOfTheDismissedReviewAndAppendsTheResolution() throws IOException {
        var own = ownReview(FINDINGS);
        reviews(own);

        reviewer.review(pullRequest, "c0ffee", VulnerabilitySummary.NONE, Severity.HIGH);

        var captor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(reviewer).updateBody(any(), any(), captor.capture());
        assertThat(captor.getValue()).isEqualTo("""
            - ~~**Technolinator requests changes:** the analysis found vulnerabilities of severity high or above: 0 critical, 2 high, 3 medium, 4 low.~~

            **Technolinator:** the analysis doesn't find vulnerabilities of severity high or above anymore, they are resolved.

            %s""".formatted(PullRequestReviewer.MARKER));
    }

    @Test
    void carriesTheHistoryOverToTheReplacingReview() throws IOException {
        var first = new VulnerabilitySummary(0, 3, 0, 0, 0);
        var second = new VulnerabilitySummary(0, 2, 0, 0, 0);
        var third = new VulnerabilitySummary(0, 1, 0, 0, 0);
        var own = review(GHPullRequestReviewState.CHANGES_REQUESTED, PullRequestReviewer.body(PullRequestReviewer.body(first, Severity.HIGH), second, Severity.HIGH), BOT);
        reviews(own);

        reviewer.review(pullRequest, "c0ffee", third, Severity.HIGH);

        var captor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(builder).body(captor.capture());
        var lines = captor.getValue().lines().toList();
        assertThat(lines.get(0)).startsWith("- ~~**Technolinator requests changes:**").contains("3 high").endsWith("~~");
        assertThat(lines.get(1)).startsWith("- ~~**Technolinator requests changes:**").contains("2 high").endsWith("~~");
        assertThat(lines.get(3)).startsWith("**Technolinator requests changes:**").contains("1 high");
    }

    @Test
    void updatesTheTextOfTheReviewAsTheInstallationOfTheApp() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
        var received = new java.util.concurrent.CompletableFuture<String[]>();
        server.createContext("/", exchange -> {
            var body = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            received.complete(new String[]{exchange.getRequestMethod(), exchange.getRequestURI().getPath(), exchange.getRequestHeaders().getFirst("Authorization"), body});
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            var github = mock(org.kohsuke.github.GitHub.class);
            var app = mock(org.kohsuke.github.GHApp.class);
            var installation = mock(org.kohsuke.github.GHAppInstallation.class);
            var clientProvider = mock(io.quarkiverse.githubapp.GitHubClientProvider.class);
            var tokenProvider = mock(io.quarkiverse.githubapp.InstallationTokenProvider.class);
            var token = mock(io.quarkiverse.githubapp.InstallationTokenProvider.InstallationToken.class);
            when(clientProvider.getApplicationClient()).thenReturn(github);
            when(github.getApp()).thenReturn(app);
            when(github.getApiUrl()).thenReturn("http://localhost:%d/".formatted(server.getAddress().getPort()));
            when(app.getInstallationByRepository("acme", "shop")).thenReturn(installation);
            when(installation.getId()).thenReturn(42L);
            when(tokenProvider.getInstallationToken(42L)).thenReturn(token);
            when(token.token()).thenReturn("s3cr3t");
            var repository = mock(org.kohsuke.github.GHRepository.class);
            when(repository.getOwnerName()).thenReturn("acme");
            when(repository.getName()).thenReturn("shop");
            when(repository.getFullName()).thenReturn("acme/shop");
            when(pullRequest.getRepository()).thenReturn(repository);
            when(pullRequest.getNumber()).thenReturn(1);
            var review = mock(GHPullRequestReview.class);
            when(review.getId()).thenReturn(7L);

            new PullRequestReviewer(mock(BotIdentity.class), clientProvider, tokenProvider).updateBody(pullRequest, review, "~~old~~ \"new\"");

            var request = received.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(request[0]).isEqualTo("PUT");
            assertThat(request[1]).isEqualTo("/repos/acme/shop/pulls/1/reviews/7");
            assertThat(request[2]).isEqualTo("Bearer s3cr3t");
            assertThat(request[3]).isEqualTo("{\"body\":\"~~old~~ \\\"new\\\"\"}");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void doesNotStrikeThroughTheSameStatusWhenRequestingChangesAgain() throws IOException {
        var dismissedByHuman = review(GHPullRequestReviewState.DISMISSED, PullRequestReviewer.body(FINDINGS, Severity.HIGH), BOT);
        reviews(dismissedByHuman);

        var action = reviewer.review(pullRequest, "c0ffee", FINDINGS, Severity.HIGH);

        assertThat(action).isEqualTo(PullRequestReviewer.Action.REQUESTED_CHANGES);
        verify(builder).body(PullRequestReviewer.body(FINDINGS, Severity.HIGH));
    }

    @Test
    void keepsTheHistoryWhenVulnerabilitiesReturnAfterBeingResolved() throws IOException {
        var resolved = review(GHPullRequestReviewState.DISMISSED, PullRequestReviewer.resolvedBody(PullRequestReviewer.body(FINDINGS, Severity.HIGH), Severity.HIGH), BOT);
        reviews(resolved);

        var action = reviewer.review(pullRequest, "c0ffee", FINDINGS, Severity.HIGH);

        assertThat(action).isEqualTo(PullRequestReviewer.Action.REQUESTED_CHANGES);
        var captor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(builder).body(captor.capture());
        assertThat(captor.getValue().lines().filter(line -> line.startsWith("- ~~"))).hasSize(2);
    }

    @Test
    void doesNotRepeatAResolutionAlreadyTold() throws IOException {
        var resolved = review(GHPullRequestReviewState.DISMISSED, PullRequestReviewer.resolvedBody(PullRequestReviewer.body(FINDINGS, Severity.HIGH), Severity.HIGH), BOT);
        reviews(resolved);

        var action = reviewer.review(pullRequest, "c0ffee", VulnerabilitySummary.NONE, Severity.HIGH);

        assertThat(action).isEqualTo(PullRequestReviewer.Action.NONE);
        verify(reviewer, never()).updateBody(any(), any(), anyString());
    }

    @Test
    void updatesTheTextOfAReviewDismissedByHumans() throws IOException {
        var dismissed = review(GHPullRequestReviewState.DISMISSED, PullRequestReviewer.body(FINDINGS, Severity.HIGH), BOT);
        reviews(dismissed);

        var action = reviewer.review(pullRequest, "c0ffee", VulnerabilitySummary.NONE, Severity.HIGH);

        assertThat(action).isEqualTo(PullRequestReviewer.Action.UPDATED);
        verify(dismissed, never()).dismiss(any());
        verify(reviewer).updateBody(pullRequest, dismissed, PullRequestReviewer.resolvedBody(dismissed.getBody(), Severity.HIGH));
    }

    @Test
    void leavesForeignAndOtherReviewsAlone() throws IOException {
        var body = PullRequestReviewer.body(FINDINGS, Severity.HIGH);
        var byHuman = review(GHPullRequestReviewState.CHANGES_REQUESTED, body, "alice");
        var approvedByApp = review(GHPullRequestReviewState.APPROVED, body, BOT);
        var commentedByApp = review(GHPullRequestReviewState.COMMENTED, body, BOT);
        var otherOfApp = review(GHPullRequestReviewState.CHANGES_REQUESTED, "please fix", BOT);
        var withoutBody = review(GHPullRequestReviewState.CHANGES_REQUESTED, null, BOT);
        reviews(byHuman, approvedByApp, commentedByApp, otherOfApp, withoutBody);

        var action = reviewer.review(pullRequest, "c0ffee", VulnerabilitySummary.NONE, Severity.HIGH);

        assertThat(action).isEqualTo(PullRequestReviewer.Action.NONE);
        for (var review : new GHPullRequestReview[]{byHuman, approvedByApp, commentedByApp, otherOfApp, withoutBody}) {
            verify(review, never()).dismiss(any());
        }
        verify(reviewer, never()).updateBody(any(), any(), anyString());
    }
}
