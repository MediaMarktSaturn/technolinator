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
import java.util.List;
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
        Mockito.doNothing().when(reviewer).hide(any(), any());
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
        verify(reviewer, never()).hide(any(), any());
    }

    @Test
    void replacesTheReviewTellingOtherNumbers() throws IOException {
        var own = ownReview(new VulnerabilitySummary(0, 1, 0, 0, 0));
        reviews(own);

        var action = reviewer.review(pullRequest, "c0ffee", FINDINGS, Severity.HIGH);

        assertThat(action).isEqualTo(PullRequestReviewer.Action.REQUESTED_CHANGES);
        verify(own).dismiss(anyString());
        verify(builder).create();
        verify(reviewer).hide(pullRequest, List.of(own));
    }

    @Test
    void hidesAllReviewsBeforeTheNewOneAsItTellsTheirHistory() throws IOException {
        var resolved = review(GHPullRequestReviewState.DISMISSED, PullRequestReviewer.resolvedBody(PullRequestReviewer.body(FINDINGS, Severity.HIGH), Severity.HIGH), BOT);
        var foreign = review(GHPullRequestReviewState.CHANGES_REQUESTED, "please fix", "alice");
        var replaced = ownReview(new VulnerabilitySummary(0, 1, 0, 0, 0));
        reviews(resolved, foreign, replaced);

        reviewer.review(pullRequest, "c0ffee", FINDINGS, Severity.HIGH);

        verify(reviewer).hide(pullRequest, List.of(resolved, replaced));
    }

    @Test
    void requestsChangesEvenIfOutdatedReviewsCanNotBeHidden() throws IOException {
        var own = ownReview(new VulnerabilitySummary(0, 1, 0, 0, 0));
        reviews(own);
        Mockito.doThrow(new IOException("forbidden")).when(reviewer).hide(any(), any());

        var action = reviewer.review(pullRequest, "c0ffee", FINDINGS, Severity.HIGH);

        assertThat(action).isEqualTo(PullRequestReviewer.Action.REQUESTED_CHANGES);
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
        verify(reviewer, never()).hide(any(), any());
    }

    @Test
    void keepsTheResolvedReviewVisibleAndHidesTheOnesBefore() throws IOException {
        var older = review(GHPullRequestReviewState.DISMISSED, PullRequestReviewer.body(new VulnerabilitySummary(0, 1, 0, 0, 0), Severity.HIGH), BOT);
        var latest = ownReview(FINDINGS);
        reviews(older, latest);

        reviewer.review(pullRequest, "c0ffee", VulnerabilitySummary.NONE, Severity.HIGH);

        verify(reviewer).updateBody(any(), Mockito.eq(latest), anyString());
        verify(reviewer).hide(pullRequest, List.of(older));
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

    /**
     * Stands in for the REST and GraphQL API of GitHub, answering every request with [response]
     */
    private record FakeGitHub(com.sun.net.httpserver.HttpServer server, java.util.concurrent.BlockingQueue<String[]> requests, PullRequestReviewer reviewer)
        implements AutoCloseable {

        static FakeGitHub start(GHPullRequest pullRequest, String response) throws IOException {
            var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
            var requests = new java.util.concurrent.LinkedBlockingQueue<String[]>();
            server.createContext("/", exchange -> {
                var body = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                requests.add(new String[]{exchange.getRequestMethod(), exchange.getRequestURI().getPath(), exchange.getRequestHeaders().getFirst("Authorization"), body});
                var bytes = response.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length == 0 ? -1 : bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();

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
            return new FakeGitHub(server, requests, new PullRequestReviewer(mock(BotIdentity.class), clientProvider, tokenProvider));
        }

        String[] nextRequest() throws InterruptedException {
            return requests.poll(5, java.util.concurrent.TimeUnit.SECONDS);
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    @Test
    void updatesTheTextOfTheReviewAsTheInstallationOfTheApp() throws Exception {
        try (var github = FakeGitHub.start(pullRequest, "")) {
            var review = mock(GHPullRequestReview.class);
            when(review.getId()).thenReturn(7L);

            github.reviewer().updateBody(pullRequest, review, "~~old~~ \"new\"");

            var request = github.nextRequest();
            assertThat(request[0]).isEqualTo("PUT");
            assertThat(request[1]).isEqualTo("/repos/acme/shop/pulls/1/reviews/7");
            assertThat(request[2]).isEqualTo("Bearer s3cr3t");
            assertThat(request[3]).isEqualTo("{\"body\":\"~~old~~ \\\"new\\\"\"}");
        }
    }

    @Test
    void hidesReviewsAsOutdatedByOneGraphQlRequest() throws Exception {
        try (var github = FakeGitHub.start(pullRequest, "{\"data\":{}}")) {
            var first = mock(GHPullRequestReview.class);
            when(first.getNodeId()).thenReturn("PRR_1");
            var second = mock(GHPullRequestReview.class);
            when(second.getNodeId()).thenReturn("PRR_2");

            github.reviewer().hide(pullRequest, List.of(first, second));

            var request = github.nextRequest();
            assertThat(request[0]).isEqualTo("POST");
            assertThat(request[1]).isEqualTo("/graphql");
            assertThat(request[2]).isEqualTo("Bearer s3cr3t");
            var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(request[3]);
            assertThat(json.path("query").asText()).isEqualTo("mutation($id0: ID!, $id1: ID!) {"
                + " m0: minimizeComment(input: {subjectId: $id0, classifier: OUTDATED}) { clientMutationId }"
                + " m1: minimizeComment(input: {subjectId: $id1, classifier: OUTDATED}) { clientMutationId } }");
            assertThat(json.path("variables").path("id0").asText()).isEqualTo("PRR_1");
            assertThat(json.path("variables").path("id1").asText()).isEqualTo("PRR_2");
        }
    }

    @Test
    void failsToHideIfGitHubRefuses() throws Exception {
        try (var github = FakeGitHub.start(pullRequest, "{\"errors\":[{\"message\":\"Resource not accessible by integration\"}]}")) {
            var review = mock(GHPullRequestReview.class);
            when(review.getNodeId()).thenReturn("PRR_1");

            org.assertj.core.api.Assertions.assertThatThrownBy(() -> github.reviewer().hide(pullRequest, List.of(review)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Resource not accessible by integration");
        }
    }

    @Test
    void knowsTheGraphQlEndpoint() {
        assertThat(PullRequestReviewer.graphQlUrl("https://api.github.com")).isEqualTo("https://api.github.com/graphql");
        assertThat(PullRequestReviewer.graphQlUrl("https://github.example.com/api/v3")).isEqualTo("https://github.example.com/api/graphql");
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
        verify(reviewer, never()).hide(any(), any());
    }
}
