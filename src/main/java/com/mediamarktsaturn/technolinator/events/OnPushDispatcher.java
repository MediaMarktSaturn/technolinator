package com.mediamarktsaturn.technolinator.events;

import com.mediamarktsaturn.technolinator.Command;
import com.mediamarktsaturn.technolinator.Commons;
import com.mediamarktsaturn.technolinator.Result;
import com.mediamarktsaturn.technolinator.git.BranchAnalysisConfig;
import com.mediamarktsaturn.technolinator.git.TechnolinatorConfig;
import com.mediamarktsaturn.technolinator.report.FailureReporter;
import com.mediamarktsaturn.technolinator.sbom.DependencyTrackClientHttpException;
import com.mediamarktsaturn.technolinator.sbom.Project;
import com.mediamarktsaturn.technolinator.status.CommitStatusMetricsUpdater;
import com.mediamarktsaturn.technolinator.status.CommitStatuses;
import io.micrometer.core.instrument.Tag;
import io.quarkiverse.githubapp.ConfigFile;
import io.quarkiverse.githubapp.event.Push;
import io.quarkus.logging.Log;
import io.smallrye.mutiny.TimeoutException;
import io.smallrye.mutiny.Uni;
import io.smallrye.mutiny.unchecked.Unchecked;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.kohsuke.github.GHCommitState;
import org.kohsuke.github.GHCommitStatus;
import org.kohsuke.github.GHEventPayload;
import org.kohsuke.github.GHRepository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;

/**
 * Handles GitHub push notifications
 */
@ApplicationScoped
public class OnPushDispatcher extends DispatcherBase {

    @ConfigProperty(name = "app.use_pending_commit_status")
    boolean usePendingCommitStatus;

    @Inject
    CommitStatusMetricsUpdater metricsUpdater;

    @Inject
    BranchAnalysisConfig branches = BranchAnalysisConfig.DISABLED;

    /**
     * Called by the quarkus-github-ap extension on any push event of repositories having the app installed.
     * Repo-specific configuration is shipped optionally if available at `.github/technolinator.yml`
     */
    @SuppressWarnings("unused")
    // called by the quarkus-github-app extension
    void onPush(@Push GHEventPayload.Push pushPayload, @ConfigFile(CONFIG_FILE) Optional<TechnolinatorConfig> config) {
        if (pushPayload.isDeleted()) {
            // nothing left to analyze, the Dependency-Track projects of deleted branches are archived by the housekeeping
            Log.debugf("Ref %s of repository %s was deleted, ignoring.", pushPayload.getRef(), pushPayload.getRepository().getFullName());
            return;
        }
        var traceId = createTraceId();
        var event = new PushEvent(pushPayload, config);
        final var commitSha = getEventCommit(pushPayload);

        final var metadata = new Command.Metadata(event.ref(), event.repository().getFullName(), traceId, commitSha);
        metadata.writeToMDC();

        // metric tags
        final var status = eligibility(event);
        if (status == MetricStatusRepo.ELIGIBLE_FOR_ANALYSIS) {
            analyze(event, metadata).subscribe().withSubscriber(Commons.NOOP_SUBSCRIBER);
        }

        meterRegistry.counter("repo_push", List.of(
                Tag.of("status", status.name()),
                Tag.of("repo", event.repository().getName())
            )
        ).increment();
    }

    /**
     * Tells whether the pushed ref is to be analyzed, which is only the case for the default branch of enabled repositories,
     * and for the branches matching {@code app.branches.analyze.pattern}.
     * Requires the {@link Command.Metadata} of the push to be written to the MDC.
     */
    MetricStatusRepo eligibility(PushEvent event) {
        var repoUrl = event.repoUrl();
        if (!isEnabledByConfig(event.repository().getName())) {
            Log.infof("Repo %s excluded by global config", repoUrl);
            return MetricStatusRepo.DISABLED_BY_CONFIG;
        } else if (!event.config().map(TechnolinatorConfig::enable).orElse(true)) {
            Log.infof("Disabled for repo %s by repo config", repoUrl);
            return MetricStatusRepo.DISABLED_BY_REPO;
        } else if (!isBranchEligibleForAnalysis(event) && !isNonDefaultBranchEligibleForAnalysis(event)) {
            Log.infof("Ref %s of repository %s not eligible for analysis, ignoring.", event.ref(), repoUrl);
            return MetricStatusRepo.NON_DEFAULT_BRANCH;
        } else {
            Log.infof("Ref %s of repository %s eligible for analysis", event.ref(), repoUrl);
            return MetricStatusRepo.ELIGIBLE_FOR_ANALYSIS;
        }
    }

    /**
     * Analyzes the pushed ref, which needs to be {@link #eligibility(PushEvent) eligible}, and reports the outcome via commit status,
     * status issue and metrics. Nothing happens before the returned {@link Uni} is subscribed to, it never fails.
     */
    Uni<Void> analyze(PushEvent event, Command.Metadata metadata) {
        final var repo = event.repository();
        final var repoName = repo.getName();
        final var repoUrl = event.repoUrl();
        final var pushRef = event.ref();
        final var commitSha = metadata.commitSha();
        // the status issue tells about the default branch only, other branches are only analyzed and uploaded
        final var defaultBranch = event.isDefaultBranch();

        return Uni.createFrom().deferred(() -> {
            metadata.writeToMDC();
            metricsPublisher.reportLanguages(repo);
            metricsPublisher.reportAnalysisStart(repoName, "push");

            final var pendingWritten = new AtomicBoolean();
            if (usePendingCommitStatus) {
                statusCommit(repo, commitSha, defaultBranch, metadata)
                    .chain(statusCommit -> statusCommit
                        .map(commit -> {
                            pendingWritten.set(true);
                            return createGHCommitStatus(commit, repo, GHCommitState.PENDING, null, "SBOM creation running", metadata).replaceWithVoid();
                        })
                        .orElseGet(() -> Uni.createFrom().voidItem()))
                    // Uni events handled upstream, just need to run pipeline
                    .subscribe().withSubscriber(Commons.NOOP_SUBSCRIBER);
            }
            // a pending status of the push must not stay, even if a pull-request tells about the commit meanwhile
            final BooleanSupplier ownStatus = () -> defaultBranch || pendingWritten.get();

            final var analysisStartedAt = Instant.now();
            final double analysisStart = System.currentTimeMillis();
            DoubleSupplier duration = () -> System.currentTimeMillis() - analysisStart;
            return Uni.createFrom().deferred(() -> handler.onPush(event, metadata))
                .ifNoItem().after(analysisTimeout).fail()
                .chain(outcome -> statusCommit(repo, commitSha, ownStatus.getAsBoolean(), metadata)
                    .chain(statusCommit -> reportAnalysisResult(outcome.project(), repo, statusCommit, metadata, defaultBranch, outcome.statusIssueUrl())))
                .onFailure().recoverWithUni(failure -> {
                    metadata.writeToMDC();
                    Log.errorf(failure, "Failed to handle ref %s of repository %s", pushRef, repoUrl);
                    var statusIssueUrl = failure instanceof TimeoutException && defaultBranch
                        ? reportTimeout(repo, metadata, analysisStartedAt, event.config())
                        : Uni.createFrom().item(Optional.<String>empty());
                    return statusIssueUrl.chain(issueUrl -> statusCommit(repo, commitSha, ownStatus.getAsBoolean(), metadata)
                        .chain(statusCommit -> reportFailure(repo, statusCommit, failure, issueUrl, metadata)));
                }).onTermination().invoke(() -> metricsPublisher.reportAnalysisCompletion(repoName, "push"))
                .onItem().invoke(pushResult -> {
                    metadata.writeToMDC();
                    Log.infof("Handling completed for ref %s of repository %s", pushRef, repoUrl);
                    meterRegistry.counter("analysis_duration_ms", List.of(
                        Tag.of("repo", repoName),
                        Tag.of("failure", "")
                    )).increment(duration.getAsDouble());
                    meterRegistry.counter("analysis_status", List.of(
                        Tag.of("repo", repoName),
                        Tag.of("status", pushResult.metricStatus.name()))
                    ).increment();
                })
                .onFailure().invoke(failure -> {
                    metadata.writeToMDC();
                    Log.errorf(failure, "Handling failed for ref %s of repository %s", pushRef, repoUrl);
                    meterRegistry.counter("analysis_duration_ms", List.of(
                        Tag.of("repo", repoName),
                        Tag.of("failure", failure.getClass().getSimpleName())
                    )).increment(duration.getAsDouble());
                })
                .onFailure().recoverWithNull()
                .replaceWithVoid();
        });
    }

    /**
     * @return the link to the status issue telling about the timeout, empty if there is none
     */
    Uni<Optional<String>> reportTimeout(GHRepository repo, Command.Metadata metadata, Instant started, Optional<TechnolinatorConfig> config) {
        if (failureReporter == null) {
            return Uni.createFrom().item(Optional.empty());
        }
        return failureReporter.onDefaultBranchTimeout(new FailureReporter.Context(repo, metadata, started, config));
    }

    /**
     * @param statusIssueUrl the status issue telling about the failure, which the commit status links to
     */
    Uni<PushResult> reportFailure(GHRepository repo, Optional<String> commitSha, Throwable failure, Optional<String> statusIssueUrl, Command.Metadata metadata) {
        var reason = failure instanceof TimeoutException ? "timed out" : "failed";
        return commitSha
            .map(commit -> createGHCommitStatus(commit, repo, GHCommitState.FAILURE, statusIssueUrl.orElse(null), "SBOM analysis " + reason, metadata)
                .map(commitStatus -> new PushResult(commitStatus, MetricStatusAnalysis.ERROR)))
            .orElseGet(() -> Uni.createFrom().item(new PushResult(null, MetricStatusAnalysis.ERROR)));
    }

    /**
     * The commit to write the status of a push analysis to. The pushed commit of a branch other than the default one might be the head of a
     * pull-request, whose analysis tells about its vulnerabilities by a check run, or by the very same commit status if check runs are switched off
     * or denied. The push doesn't add a second status next to the check run, and doesn't hide the verdict of the commit status, as either might be
     * required to merge. So the push writes no status if the commit has the check run of a pull-request, or if the latest commit status is such
     * a verdict. Without knowing them, it's written.
     *
     * @param ownStatus whether the status is written regardless of pull-requests, which is the case for the default branch
     */
    Uni<Optional<String>> statusCommit(GHRepository repo, Optional<String> commitSha, boolean ownStatus, Command.Metadata metadata) {
        if (ownStatus || commitSha.isEmpty() || !Boolean.TRUE.equals(enabledCommitStatusWrite)) {
            return Uni.createFrom().item(commitSha);
        }
        var commit = commitSha.get();
        return Uni.createFrom().item(Unchecked.supplier(() -> pullRequestStatus(repo, commit, metadata)))
            .map(pullRequestStatus -> {
                if (pullRequestStatus.isPresent()) {
                    metadata.writeToMDC();
                    Log.infof("Not setting the commit status of repo %s commit %s, a pull-request tells about its vulnerabilities already: %s",
                        repo.getFullName(), commit, pullRequestStatus.get());
                    return Optional.<String>empty();
                }
                return commitSha;
            })
            .onFailure().recoverWithItem(failure -> {
                metadata.writeToMDC();
                Log.warnf(failure, "Could not read the commit status of repo %s commit %s", repo.getFullName(), commit);
                return commitSha;
            });
    }

    /**
     * Blocking.
     *
     * @return what tells about the vulnerabilities of a pull-request for the commit already, empty if there is nothing
     */
    private Optional<String> pullRequestStatus(GHRepository repo, String commitSha, Command.Metadata metadata) {
        if (checkRunWrite && hasPullRequestCheckRun(repo, commitSha, metadata)) {
            return Optional.of("check run " + VulnerabilityCommitStatus.CHECK_RUN_NAME);
        }
        return latestStatusDescription(repo, commitSha).filter(VulnerabilityCommitStatus::isVerdict);
    }

    /**
     * Blocking. If the check runs can't be read, e.g. because the app lacks the permission and pull-requests get a commit status therefore,
     * there is none.
     */
    private static boolean hasPullRequestCheckRun(GHRepository repo, String commitSha, Command.Metadata metadata) {
        try {
            for (var checkRun : repo.getCheckRuns(commitSha, Map.of("check_name", VulnerabilityCommitStatus.CHECK_RUN_NAME))) {
                if (VulnerabilityCommitStatus.CHECK_RUN_NAME.equals(checkRun.getName())) {
                    return true;
                }
            }
        } catch (RuntimeException failure) {
            metadata.writeToMDC();
            Log.warnf(failure, "Could not read the check runs of repo %s commit %s", repo.getFullName(), commitSha);
        }
        return false;
    }

    /**
     * Blocking.
     *
     * @return the description of the latest status written by Technolinator for the commit, empty if there is none
     */
    private static Optional<String> latestStatusDescription(GHRepository repo, String commitSha) {
        for (var status : repo.listCommitStatuses(commitSha)) {
            if (CommitStatuses.CONTEXT.equals(status.getContext())) {
                return Optional.ofNullable(status.getDescription());
            }
        }
        return Optional.empty();
    }

    Uni<PushResult> reportAnalysisResult(Result<Project> uploadResult, GHRepository repo, Optional<String> commitSha, Command.Metadata metadata) {
        return reportAnalysisResult(uploadResult, repo, commitSha, metadata, true, Optional.empty());
    }

    /**
     * @param trackMetrics   whether the Dependency-Track metrics are added to the commit status later on, which is for the default branch only,
     *                       as they tell about the latest version of the projects
     * @param statusIssueUrl the status issue telling about the failure of the analysis, which the commit status of a failure links to
     */
    Uni<PushResult> reportAnalysisResult(Result<Project> uploadResult, GHRepository repo, Optional<String> commitSha, Command.Metadata metadata,
                                         boolean trackMetrics, Optional<String> statusIssueUrl) {
        final GHCommitState state;
        final MetricStatusAnalysis metricStatus;
        final String url;
        final String desc;
        // the projects the status tells about
        List<String> projectIds = List.of();
        switch (uploadResult) {
            case Result.Success<Project> s -> {
                state = GHCommitState.SUCCESS;
                switch (s.result()) {
                    case Project.Available a -> {
                        url = a.url();
                        desc = "SBOM available";
                        metricStatus = MetricStatusAnalysis.OK;
                        projectIds = List.of(a.projectId());
                    }
                    case Project.List l -> {
                        url = l.url();
                        desc = "SBOMs available";
                        metricStatus = MetricStatusAnalysis.OK;
                        projectIds = l.projectIds();
                    }
                    case Project.None n -> {
                        url = null;
                        desc = "no SBOM available";
                        metricStatus = MetricStatusAnalysis.NONE;
                    }
                }
            }
            case Result.Failure<Project> f -> {
                desc = getDescriptionFromFailure(f);
                state = GHCommitState.ERROR;
                metricStatus = MetricStatusAnalysis.ERROR;
                url = statusIssueUrl.orElse(null);
            }
        }

        // without a commit there's nothing to attach the status to, but the outcome is still worth a metric
        final var trackedProjectIds = projectIds;
        return commitSha
            .map(commit -> createGHCommitStatus(commit, repo, state, url, desc, metadata)
                .invoke(() -> {
                    if (trackMetrics) {
                        trackDependencyTrackMetrics(repo, commit, state, url, desc, trackedProjectIds);
                    }
                })
                .map(commitStatus -> new PushResult(commitStatus, metricStatus)))
            .orElseGet(() -> Uni.createFrom().item(new PushResult(null, metricStatus)));
    }

    /**
     * Dependency-Track analyses the uploaded SBOM after the commit status was written, so it's asked for its risk score and vulnerabilities
     * later on, to add them to the status, see {@link CommitStatusMetricsUpdater}. The metrics are the ones of the projects uploaded by the analysis.
     */
    private void trackDependencyTrackMetrics(GHRepository repo, String commitSha, GHCommitState state, String url, String description, List<String> projectIds) {
        if (metricsUpdater != null && Boolean.TRUE.equals(enabledCommitStatusWrite)
            && state == GHCommitState.SUCCESS && CommitStatuses.isSbomAvailable(description) && !projectIds.isEmpty()) {
            metricsUpdater.track(new CommitStatusMetricsUpdater.Target(repo.getFullName(), commitSha, url, description, projectIds));
        }
    }

    static Optional<String> getEventCommit(GHEventPayload.Push pushPayload) {
        final String commitSha;
        if (pushPayload.getHead() != null) {
            commitSha = pushPayload.getHead();
        } else if (!pushPayload.getCommits().isEmpty()) {
            commitSha = pushPayload.getCommits().get(pushPayload.getCommits().size() - 1).getSha();
        } else {
            commitSha = null;
        }
        if (commitSha != null && !commitSha.isBlank()) {
            return Optional.of(commitSha);
        } else {
            return Optional.empty();
        }
    }

    static boolean isBranchEligibleForAnalysis(PushEvent event) {
        return event.ref().equals(PushEvent.BRANCH_REF_PREFIX + event.defaultBranch());
    }

    /**
     * @return whether the pushed ref is a branch other than the default one that is configured to be analyzed
     */
    boolean isNonDefaultBranchEligibleForAnalysis(PushEvent event) {
        return event.ref().startsWith(PushEvent.BRANCH_REF_PREFIX) && branches.uploads(event);
    }

    static String getDescriptionFromFailure(Result.Failure<Project> failure) {
        if (failure.cause() instanceof DependencyTrackClientHttpException) {
            return "SBOM creation failed: " + failure.cause().getMessage();
        } else {
            return "SBOM creation failed";
        }
    }

    record PushResult(
        GHCommitStatus commitStatus,
        MetricStatusAnalysis metricStatus
    ) {
    }
}
