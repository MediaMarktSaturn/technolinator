package com.mediamarktsaturn.technolinator.events;

import com.mediamarktsaturn.technolinator.Command;
import com.mediamarktsaturn.technolinator.Commons;
import com.mediamarktsaturn.technolinator.Result;
import com.mediamarktsaturn.technolinator.git.TechnolinatorConfig;
import com.mediamarktsaturn.technolinator.report.FailureReporter;
import com.mediamarktsaturn.technolinator.report.PullRequestReviewer;
import com.mediamarktsaturn.technolinator.sbom.Project;
import com.mediamarktsaturn.technolinator.sbom.VulnerabilitySummary;
import io.micrometer.core.instrument.Tag;
import io.quarkiverse.githubapp.ConfigFile;
import io.quarkiverse.githubapp.GitHubConfigFileProvider;
import io.quarkiverse.githubapp.event.Actions;
import io.quarkiverse.githubapp.event.PullRequest;
import io.quarkus.logging.Log;
import io.smallrye.mutiny.TimeoutException;
import io.smallrye.mutiny.Uni;
import io.smallrye.mutiny.infrastructure.Infrastructure;
import io.smallrye.mutiny.unchecked.Unchecked;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.kohsuke.github.GHCheckRunBuilder;
import org.kohsuke.github.GHCommitState;
import org.kohsuke.github.GHEventPayload;
import org.kohsuke.github.GHPullRequest;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.HttpException;
import org.kohsuke.github.GHUser;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.DoubleSupplier;

@ApplicationScoped
public class OnPullRequestDispatcher extends DispatcherBase {

    private static final List<String> RELEVANT_ACTIONS = List.of(Actions.OPENED, Actions.SYNCHRONIZE, Actions.REOPENED);

    @ConfigProperty(name = "app.pull_requests.ignore_bots")
    boolean ignoreBotPullRequests;

    @ConfigProperty(name = "app.pull_requests.enabled")
    boolean enabled;

    /**
     * Whether pull-requests with vulnerabilities at or above the threshold get a review requesting changes
     */
    @ConfigProperty(name = "app.pull_requests.request_changes.enabled")
    boolean requestChanges;

    @Inject
    PullRequestReviewer reviewer;

    /**
     * Severity from which vulnerabilities fail the commit status of a pull-request, or {@value VulnerabilitySummary#NO_THRESHOLD}.
     * The default applies if the dispatcher isn't created by the container.
     */
    @ConfigProperty(name = "app.commit_status.vulnerability_threshold")
    String vulnerabilityThresholdConfig = "high";

    @Inject
    GitHubConfigFileProvider configFileProvider;

    @SuppressWarnings("unused")
    void onPullRequest(@PullRequest GHEventPayload.PullRequest prPayload, @ConfigFile(CONFIG_FILE) Optional<TechnolinatorConfig> defaultBranchConfig) {
        if (!enabled) {
            if (Log.isDebugEnabled()) {
                Log.debug("PR analysis is disabled");
            }
            return;
        }
        if (!RELEVANT_ACTIONS.contains(prPayload.getAction())) {
            if (Log.isDebugEnabled()) {
                Log.debugf("Ignoring PR action %s", prPayload.getAction());
            }
            return;
        }

        var traceId = createTraceId();
        var pullRequest = prPayload.getPullRequest();
        var pushRef = pullRequest.getHead().getRef();
        var repo = prPayload.getRepository();
        var repoUrl = repo.getHtmlUrl();
        final var commitSha = pullRequest.getHead().getSha();

        final var metadata = new Command.Metadata(pushRef, repo.getFullName(), traceId, Optional.of(commitSha));
        metadata.writeToMDC();

        final var config = headConfig(repo, commitSha, defaultBranchConfig);

        // metric tags
        final MetricStatusRepo status;
        final var repoName = repo.getName();

        if (!isEnabledByConfig(repoName)) {
            Log.infof("Repo %s excluded by global config", repoUrl);
            status = MetricStatusRepo.DISABLED_BY_CONFIG;
        } else if (!config.map(TechnolinatorConfig::enable).orElse(true)) {
            Log.infof("Disabled for repo %s by repository config", repoUrl);
            status = MetricStatusRepo.DISABLED_BY_REPO;
        } else if (!config.map(TechnolinatorConfig::enablePullRequestReport).orElse(true)) {
            Log.infof("Pull-request reports disabled by repo %s", repoUrl);
            status = MetricStatusRepo.DISABLED_PR_REPORTS;
        } else if (ignoreBotPullRequest(prPayload)) {
            Log.infof("Ignored bot pull-request %s of repository %s", prPayload.getNumber(), repoUrl);
            status = MetricStatusRepo.BOT_PR_IGNORED;
        } else {
            status = MetricStatusRepo.ELIGIBLE_FOR_ANALYSIS;
            Log.infof("Analyzing pull-request %s of repository %s", prPayload.getNumber(), repoUrl);
            metricsPublisher.reportAnalysisStart(repoName, "pull-request");

            final var analysisStartedAt = Instant.now();
            final double analysisStart = System.currentTimeMillis();
            DoubleSupplier duration = () -> System.currentTimeMillis() - analysisStart;
            final var threshold = vulnerabilityThreshold();
            // the check run replaces the commit status, so pull-requests show a single status, see writeStatus
            final var checkRunEnabled = threshold.isPresent() && checkRunWrite;
            final var commitStatusEnabled = threshold.isPresent() && Boolean.TRUE.equals(enabledCommitStatusWrite);
            final var reviewEnabled = threshold.isPresent() && requestChanges;
            if (commitStatusEnabled || checkRunEnabled) {
                writeStatus(repo, pullRequest, commitSha, VulnerabilityCommitStatus.pending(), commitStatusEnabled, checkRunEnabled, metadata)
                    .subscribe().withSubscriber(Commons.NOOP_SUBSCRIBER);
            }
            handler.onPullRequest(new PullRequestEvent(prPayload, config), metadata)
                .ifNoItem().after(analysisTimeout).fail()
                .call(outcome -> outcome.vulnerabilities()
                    .map(vulnerabilities -> reportVulnerabilities(repo, pullRequest, commitSha, vulnerabilities, threshold.orElseThrow(),
                        commitStatusEnabled, checkRunEnabled, reviewEnabled, metadata))
                    .orElseGet(() -> Uni.createFrom().voidItem()))
                // the timeout is told in the comment of the pull-request first, so the commit status can link to it
                .onFailure(TimeoutException.class).call(timeout -> reportTimeout(repo, metadata, analysisStartedAt, config, pullRequest))
                .onFailure().call(failure -> commitStatusEnabled || checkRunEnabled
                    ? writeStatus(repo, pullRequest, commitSha, VulnerabilityCommitStatus.failed(failure), commitStatusEnabled, checkRunEnabled, metadata)
                    : Uni.createFrom().voidItem())
                .map(outcome -> mapToResult(outcome.project()))
                .onFailure().recoverWithItem(f -> new PullRequestResult(MetricStatusAnalysis.ERROR))
                .onTermination().invoke(() -> {
                    metricsPublisher.reportAnalysisCompletion(repoName, "pull-request");
                })
                .subscribe().with(
                    prResult -> {
                        metadata.writeToMDC();
                        Log.infof("Handling completed for pull-request %s of repository %s", prPayload.getNumber(), repoUrl);
                        meterRegistry.counter("vulnerability_report_duration_ms", List.of(
                            Tag.of("repo", repoName),
                            Tag.of("failure", "")
                        )).increment(duration.getAsDouble());
                        meterRegistry.counter("vulnerability_report_status", List.of(
                            Tag.of("repo", repoName),
                            Tag.of("status", prResult.status.name()))
                        ).increment();
                    },
                    failure -> {
                        metadata.writeToMDC();
                        Log.errorf(failure, "Handling failed for pull-request %s of repository %s", prPayload.getNumber(), repoUrl);
                        meterRegistry.counter("vulnerability_report_duration_ms", List.of(
                            Tag.of("repo", repoName),
                            Tag.of("failure", failure.getClass().getSimpleName())
                        )).increment(duration.getAsDouble());
                    }
                );
        }

        meterRegistry.counter("pull_request", List.of(
                Tag.of("status", status.name()),
                Tag.of("repo", repoName)
            )
        ).increment();
    }

    /**
     * The configuration of a pull-request is read from its head commit, so changes of the configuration are effective
     * (and testable) within the pull-request itself. The extension provided configuration of the default branch
     * is the fallback, if the file can't be read from the head commit.
     */
    private Optional<TechnolinatorConfig> headConfig(GHRepository repo, String commitSha, Optional<TechnolinatorConfig> defaultBranchConfig) {
        try {
            return configFileProvider.fetchConfigFile(repo, commitSha, CONFIG_FILE, ConfigFile.Source.DEFAULT, TechnolinatorConfig.class);
        } catch (RuntimeException e) {
            Log.warnf(e, "Could not read the configuration file of pull-request head %s of repository %s, falling back to the one of the default branch", commitSha, repo.getFullName());
            return defaultBranchConfig;
        }
    }

    /**
     * Tells the vulnerabilities found to the check run (or commit status) of the head commit, and to the review of the pull-request, as far as they are enabled.
     * Never fails, none of them affects the analysis.
     */
    private Uni<Void> reportVulnerabilities(GHRepository repo, GHPullRequest pullRequest, String commitSha, Result<VulnerabilitySummary> vulnerabilities,
                                            VulnerabilitySummary.Severity threshold, boolean commitStatusEnabled, boolean checkRunEnabled,
                                            boolean reviewEnabled, Command.Metadata metadata) {
        var commitStatus = commitStatusEnabled || checkRunEnabled
            ? writeStatus(repo, pullRequest, commitSha, VulnerabilityCommitStatus.of(vulnerabilities, threshold), commitStatusEnabled, checkRunEnabled, metadata)
            : Uni.createFrom().voidItem();
        return commitStatus.chain(() -> reviewEnabled ? review(pullRequest, commitSha, vulnerabilities, threshold, metadata) : Uni.createFrom().voidItem());
    }

    /**
     * Requests changes of the pull-request if there are vulnerabilities at or above the threshold, see {@link PullRequestReviewer}.
     * Nothing happens if the vulnerabilities are unknown. Never fails.
     */
    private Uni<Void> review(GHPullRequest pullRequest, String commitSha, Result<VulnerabilitySummary> vulnerabilities,
                             VulnerabilitySummary.Severity threshold, Command.Metadata metadata) {
        if (!(vulnerabilities instanceof Result.Success<VulnerabilitySummary>(var summary))) {
            return Uni.createFrom().voidItem();
        }
        return Uni.createFrom().item(Unchecked.supplier(() -> {
                metadata.writeToMDC();
                return reviewer.review(pullRequest, commitSha, summary, threshold);
            }))
            .runSubscriptionOn(Infrastructure.getDefaultWorkerPool())
            .onFailure().invoke(failure -> {
                metadata.writeToMDC();
                Log.warnf(failure, "Could not review pull-request %s", pullRequest.getHtmlUrl());
            })
            .onFailure().recoverWithNull()
            .replaceWithVoid();
    }

    /**
     * Tells the status to the check run of the head commit, or to its commit status instead, so the pull-request shows a single status.
     * The commit status is written if check runs are switched off, or if GitHub denies the check run because the app lacks the permission,
     * and only if commit statuses are enabled. Never fails.
     */
    private Uni<Void> writeStatus(GHRepository repo, GHPullRequest pullRequest, String commitSha, VulnerabilityCommitStatus status,
                                  boolean commitStatusEnabled, boolean checkRunEnabled, Command.Metadata metadata) {
        return detailsLink(repo, pullRequest, status, metadata).chain(link -> {
            if (!checkRunEnabled) {
                return commitStatusEnabled ? writeCommitStatus(repo, commitSha, status, link.url(), metadata) : Uni.createFrom().voidItem();
            }
            return writeCheckRun(repo, commitSha, status, link, metadata)
                .chain(denied -> denied && commitStatusEnabled
                    ? writeCommitStatus(repo, commitSha, status, link.url(), metadata)
                    : Uni.createFrom().voidItem());
        });
    }

    /**
     * @param url            where the commit status and the check run link to, may be null
     * @param commentMissing whether Technolinator was looked for a comment on the pull-request to link to, but has none
     */
    private record DetailsLink(String url, boolean commentMissing) {
    }

    /**
     * Where the commit status and the check run link to: the comment of Technolinator on the pull-request if the analysis failed or found
     * vulnerabilities at or above the threshold, as it tells about them, the projects of the repository in Dependency-Track otherwise.
     * If there is no comment, the projects are linked as well, except for a failed analysis: nothing in Dependency-Track tells about it,
     * so there is no link then, like for the commit status of a push. Never fails.
     */
    private Uni<DetailsLink> detailsLink(GHRepository repo, GHPullRequest pullRequest, VulnerabilityCommitStatus status, Command.Metadata metadata) {
        final var projectsUrl = status.analysisFailed() ? null : dtrackSearchUrl(repo);
        if (status.state() != GHCommitState.FAILURE || failureReporter == null) {
            return Uni.createFrom().item(new DetailsLink(projectsUrl, false));
        }
        return Uni.createFrom().item(Unchecked.supplier(() -> failureReporter.pullRequestCommentUrl(pullRequest)
                .map(commentUrl -> new DetailsLink(commentUrl, false))
                .orElseGet(() -> new DetailsLink(projectsUrl, true))))
            .onFailure().recoverWithItem(failure -> {
                metadata.writeToMDC();
                Log.warnf(failure, "Could not find the comment of pull-request %s to link to", pullRequest.getHtmlUrl());
                return new DetailsLink(projectsUrl, false);
            });
    }

    /**
     * Creates a check run for the head commit of the PR, linking to the [link].
     * Check runs of the same name replace each other, the latest counts. Never fails, a check run not written doesn't affect the analysis.
     *
     * @return whether GitHub denied the check run because the app lacks the permission *Checks: Read and write*
     */
    private Uni<Boolean> writeCheckRun(GHRepository repo, String commitSha, VulnerabilityCommitStatus status, DetailsLink link, Command.Metadata metadata) {
        final var projectsUrl = status.analysisFailed() ? null : dtrackSearchUrl(repo);
        return Uni.createFrom().item(Unchecked.supplier(() -> {
                metadata.writeToMDC();
                Log.infof("Setting repo %s commit %s check run to %s", repo.getUrl(), commitSha, status.checkRunStatus());
                var check = repo.createCheckRun(VulnerabilityCommitStatus.CHECK_RUN_NAME, commitSha)
                    .withStatus(status.checkRunStatus())
                    .add(new GHCheckRunBuilder.Output(status.description(), status.checkRunSummary(projectsUrl, link.commentMissing())));
                status.checkRunConclusion().ifPresent(check::withConclusion);
                if (link.url() != null) {
                    check.withDetailsURL(link.url());
                }
                return check.create();
            }))
            .replaceWith(false)
            .onFailure().recoverWithItem(failure -> {
                metadata.writeToMDC();
                if (isPermissionDenied(failure)) {
                    Log.warnf(failure, "Could not set commit %s check run of %s, the app lacks the permission 'Checks: Read and write', writing the commit status instead",
                        commitSha, repo.getName());
                    return true;
                }
                Log.warnf(failure, "Could not set commit %s check run of %s", commitSha, repo.getName());
                return false;
            });
    }

    /**
     * GitHub answers 403 to apps lacking a permission ("Resource not accessible by integration"), but also to exceeded rate limits.
     */
    static boolean isPermissionDenied(Throwable failure) {
        for (var cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpException http && http.getResponseCode() == 403) {
                var message = String.valueOf(http.getMessage()).toLowerCase(Locale.ROOT);
                return !message.contains("rate limit");
            }
        }
        return false;
    }

    /**
     * Sets the commit status of the head commit to the PR, linking to the [detailsUrl].
     * Never fails, a commit status not written doesn't affect the analysis.
     */
    private Uni<Void> writeCommitStatus(GHRepository repo, String commitSha, VulnerabilityCommitStatus status, String detailsUrl, Command.Metadata metadata) {
        return createGHCommitStatus(commitSha, repo, status.state(), detailsUrl, status.description(), metadata)
            .onFailure().recoverWithNull()
            .replaceWithVoid();
    }

    /**
     * @return the lowest severity of vulnerabilities making the commit status fail, empty if the commit status doesn't tell about vulnerabilities
     */
    Optional<VulnerabilitySummary.Severity> vulnerabilityThreshold() {
        return VulnerabilitySummary.Severity.parseThreshold(vulnerabilityThresholdConfig);
    }

    private Uni<Void> reportTimeout(GHRepository repo, Command.Metadata metadata, Instant started, Optional<TechnolinatorConfig> config, GHPullRequest pullRequest) {
        if (failureReporter == null) {
            return Uni.createFrom().voidItem();
        }
        return failureReporter.onPullRequestTimeout(new FailureReporter.Context(repo, metadata, started, config), pullRequest);
    }

    private PullRequestResult mapToResult(Result<Project> result) {
        MetricStatusAnalysis status = switch (result) {
            case Result.Success<Project> s -> switch (s.result()) {
                case Project.Available r -> MetricStatusAnalysis.OK;
                case Project.List l -> MetricStatusAnalysis.OK;
                case Project.None n -> MetricStatusAnalysis.NONE;
            };
            case Result.Failure<?> f -> MetricStatusAnalysis.ERROR;
        };
        return new PullRequestResult(status);
    }

    private boolean ignoreBotPullRequest(GHEventPayload.PullRequest prPayload) {
        try {
            return ignoreBotPullRequests && (isBot(prPayload.getSender()) || isBot(prPayload.getPullRequest().getUser()));
        } catch (IOException e) {
            Log.errorf(e, "Failed to determine sender/user of pr %s", prPayload.getPullRequest().getHtmlUrl());
            return false;
        }
    }

    private boolean isBot(GHUser user) throws IOException {
        return user != null &&
            ("Bot".equalsIgnoreCase(user.getType()) ||
                (user.getName() != null &&
                    (user.getName().toLowerCase(Locale.ROOT).contains("[bot]") ||
                        user.getName().toLowerCase(Locale.ROOT).endsWith("-bot"))
                ) ||
                (user.getLogin() != null &&
                    (user.getLogin().toLowerCase(Locale.ROOT).contains("[bot]") ||
                        user.getLogin().toLowerCase(Locale.ROOT).endsWith("-bot"))
                ));
    }

    record PullRequestResult(MetricStatusAnalysis status) {
    }
}
