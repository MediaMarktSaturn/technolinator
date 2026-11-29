package com.mediamarktsaturn.technolinator.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mediamarktsaturn.technolinator.Commons;
import com.mediamarktsaturn.technolinator.sbom.VulnerabilitySummary;
import io.quarkiverse.githubapp.GitHubClientProvider;
import io.quarkiverse.githubapp.InstallationTokenProvider;
import io.quarkus.logging.Log;
import jakarta.enterprise.context.ApplicationScoped;
import org.kohsuke.github.GHPullRequest;
import org.kohsuke.github.GHPullRequestReview;
import org.kohsuke.github.GHPullRequestReviewEvent;
import org.kohsuke.github.GHPullRequestReviewState;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Requests changes of a pull-request, whose analysis found vulnerabilities at or above the threshold, by a review of the GitHub app.
 * <ul>
 *     <li>The review states the number of vulnerabilities per severity, and is pinned to the analysed commit.</li>
 *     <li>It is kept as long as the analysis states the same numbers, otherwise it is dismissed and replaced by a new one, which tells the new numbers.</li>
 *     <li>If the analysis doesn't find vulnerabilities at or above the threshold anymore, the review is dismissed, so it doesn't block the merge any longer.</li>
 *     <li>The text of the review tracks the progress of the pull-request: whenever the status changes, the previous status is struck through
 *     and the new one is appended, which is either the new numbers or that the vulnerabilities are resolved.
 *     The history is carried over to replacing reviews, and the dismissed review is updated with the resolution.</li>
 * </ul>
 * Only reviews of the app, that requested changes (or did so before being dismissed) and carry the {@link #MARKER}, are touched.
 */
@ApplicationScoped
public class PullRequestReviewer {

    /**
     * Identifies the reviews written by this class
     */
    static final String MARKER = "[//]: # (Technolinator review)";

    /**
     * Start of each status line of a review, the current one as well as the struck through ones of the history
     */
    private static final String STATUS_PREFIX = "**Technolinator";
    private static final String HISTORY_PREFIX = "- ~~" + STATUS_PREFIX;
    private static final String HISTORY_SUFFIX = "~~";
    /**
     * The history is limited, so the review stays readable and far below the size limit of GitHub
     */
    private static final int MAX_HISTORY = 20;

    public enum Action {
        /**
         * A review requesting changes was written
         */
        REQUESTED_CHANGES,
        /**
         * The review requesting changes is up to date
         */
        KEPT,
        /**
         * The review requesting changes was dismissed, as the vulnerabilities are gone
         */
        DISMISSED,
        /**
         * The text of a review, which was dismissed already, was updated, as the vulnerabilities are gone
         */
        UPDATED,
        /**
         * There was nothing to do
         */
        NONE
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

    private final BotIdentity botIdentity;
    private final GitHubClientProvider clientProvider;
    private final InstallationTokenProvider tokenProvider;
    private final HttpClient httpClient = HttpClient.newBuilder()
        .connectTimeout(REQUEST_TIMEOUT)
        // respect proxies configured by system properties (https.proxyHost, ...), which the HTTP client ignores by default
        .proxy(ProxySelector.getDefault())
        .build();

    public PullRequestReviewer(BotIdentity botIdentity, GitHubClientProvider clientProvider, InstallationTokenProvider tokenProvider) {
        this.botIdentity = botIdentity;
        this.clientProvider = clientProvider;
        this.tokenProvider = tokenProvider;
    }

    /**
     * Brings the reviews of the app in line with the [vulnerabilities] of the commit.
     * Performs blocking calls to GitHub.
     *
     * @param commitSha the analysed head commit of the pull-request, may be null
     * @param threshold the lowest severity requiring changes
     */
    public Action review(GHPullRequest pullRequest, String commitSha, VulnerabilitySummary vulnerabilities, VulnerabilitySummary.Severity threshold) throws IOException {
        var own = ownReviews(pullRequest);
        var active = own.stream().filter(review -> review.getState() == GHPullRequestReviewState.CHANGES_REQUESTED).toList();
        var latest = own.isEmpty() ? null : own.getLast();
        var previousBody = latest == null ? null : latest.getBody();

        if (vulnerabilities.atOrAbove(threshold) > 0) {
            var status = requestStatus(vulnerabilities, threshold);
            if (active.size() == 1 && status.equals(currentStatus(active.getFirst().getBody()).orElse(null))) {
                return Action.KEPT;
            }
            dismiss(active, "Superseded by the new analysis");
            var review = pullRequest.createReview()
                .body(body(previousBody, status, true))
                .event(GHPullRequestReviewEvent.REQUEST_CHANGES);
            if (commitSha != null && !commitSha.isBlank()) {
                review.commitId(commitSha);
            }
            review.create();
            Log.infof("Requested changes of pull-request %s: %s", pullRequest.getHtmlUrl(), vulnerabilities.describe());
            return Action.REQUESTED_CHANGES;
        }

        if (latest == null) {
            return Action.NONE;
        }
        var status = resolvedStatus(threshold);
        if (active.isEmpty() && status.equals(currentStatus(previousBody).orElse(null))) {
            return Action.NONE;
        }
        dismiss(active, "The analysis doesn't find vulnerabilities of severity %s or above anymore".formatted(threshold.label()));
        try {
            updateBody(pullRequest, latest, resolvedBody(previousBody, threshold));
        } catch (IOException | RuntimeException e) {
            // the review is dismissed already, so not having the new status in its text mustn't fail the whole review
            Log.warnf(e, "Could not update the text of the review of pull-request %s", pullRequest.getHtmlUrl());
        }
        Log.infof("Resolved the review of pull-request %s, as there are no vulnerabilities of severity %s or above anymore", pullRequest.getHtmlUrl(), threshold.label());
        return active.isEmpty() ? Action.UPDATED : Action.DISMISSED;
    }

    /**
     * The text of a review requesting changes for the very first time
     */
    static String body(VulnerabilitySummary vulnerabilities, VulnerabilitySummary.Severity threshold) {
        return body(null, vulnerabilities, threshold);
    }

    /**
     * The text of a review requesting changes, with the status of the [previousBody] struck through
     */
    static String body(String previousBody, VulnerabilitySummary vulnerabilities, VulnerabilitySummary.Severity threshold) {
        return body(previousBody, requestStatus(vulnerabilities, threshold), true);
    }

    /**
     * The text of a review, whose vulnerabilities are resolved, with the status of the [previousBody] struck through
     */
    static String resolvedBody(String previousBody, VulnerabilitySummary.Severity threshold) {
        return body(previousBody, resolvedStatus(threshold), false);
    }

    private static String requestStatus(VulnerabilitySummary vulnerabilities, VulnerabilitySummary.Severity threshold) {
        return "%s requests changes:** the analysis found vulnerabilities of severity %s or above: %s."
            .formatted(STATUS_PREFIX, threshold.label(), vulnerabilities.describe());
    }

    private static String resolvedStatus(VulnerabilitySummary.Severity threshold) {
        return "%s:** the analysis doesn't find vulnerabilities of severity %s or above anymore, they are resolved."
            .formatted(STATUS_PREFIX, threshold.label());
    }

    private static String body(String previousBody, String status, boolean requestsChanges) {
        var history = history(previousBody, status);
        var body = new StringBuilder();
        if (!history.isEmpty()) {
            history.forEach(entry -> body.append(entry).append('\n'));
            body.append('\n');
        }
        body.append(status).append("\n\n");
        if (requestsChanges) {
            body.append("The comment of Technolinator on this pull request has the details. This review is dismissed automatically, once the analysis doesn't find vulnerabilities of this severity anymore.\n\n");
        }
        return body.append(MARKER).toString();
    }

    /**
     * @return the struck through status lines of the [previousBody], oldest first, ending with its former current status,
     * unless that is the same as the new [status] (e.g. changes are requested again after a person dismissed the review)
     */
    private static List<String> history(String previousBody, String status) {
        if (previousBody == null) {
            return List.of();
        }
        var history = new ArrayList<String>();
        for (var line : previousBody.lines().map(String::strip).toList()) {
            if (line.startsWith(HISTORY_PREFIX) && line.endsWith(HISTORY_SUFFIX)) {
                history.add(line);
            } else if (line.startsWith(STATUS_PREFIX) && !line.equals(status)) {
                history.add("- ~~" + line + HISTORY_SUFFIX);
            }
        }
        return history.size() > MAX_HISTORY ? List.copyOf(history.subList(history.size() - MAX_HISTORY, history.size())) : history;
    }

    private static Optional<String> currentStatus(String body) {
        if (body == null) {
            return Optional.empty();
        }
        return body.lines().map(String::strip).filter(line -> line.startsWith(STATUS_PREFIX)).findFirst();
    }

    /**
     * Replaces the text of the review. The GitHub client doesn't support that, so the REST API is called directly,
     * authenticated as the installation of the GitHub app, which wrote the review.
     */
    protected void updateBody(GHPullRequest pullRequest, GHPullRequestReview review, String body) throws IOException {
        var repository = pullRequest.getRepository();
        var github = clientProvider.getApplicationClient();
        var installation = github.getApp().getInstallationByRepository(repository.getOwnerName(), repository.getName());
        var token = tokenProvider.getInstallationToken(installation.getId()).token();
        var apiUrl = github.getApiUrl().replaceAll("/+$", "");
        var request = HttpRequest.newBuilder(URI.create("%s/repos/%s/pulls/%d/reviews/%d".formatted(apiUrl, repository.getFullName(), pullRequest.getNumber(), review.getId())))
            .timeout(REQUEST_TIMEOUT)
            .header("Authorization", "Bearer " + token)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of("body", body))))
            .build();
        try {
            var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                throw new IOException("GitHub answered with status %d to the update of review %d: %s".formatted(
                    response.statusCode(), review.getId(), Commons.truncate(response.body(), 500, "...")));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while updating review %d".formatted(review.getId()), e);
        }
    }

    private static void dismiss(List<GHPullRequestReview> reviews, String message) throws IOException {
        for (var review : reviews) {
            review.dismiss(message);
        }
    }

    /**
     * @return the reviews of the app, which requested changes at some point, oldest first
     */
    private List<GHPullRequestReview> ownReviews(GHPullRequest pullRequest) throws IOException {
        var app = botIdentity.login();
        var own = new ArrayList<GHPullRequestReview>();
        for (var review : pullRequest.listReviews()) {
            if ((review.getState() == GHPullRequestReviewState.CHANGES_REQUESTED || review.getState() == GHPullRequestReviewState.DISMISSED)
                && review.getBody() != null && review.getBody().contains(MARKER)
                && BotIdentity.isWrittenByApp(review.getUser() == null ? null : review.getUser().getLogin(), app)) {
                own.add(review);
            }
        }
        return own;
    }
}
