package com.mediamarktsaturn.technolinator.git;

import com.mediamarktsaturn.technolinator.events.Event;
import com.mediamarktsaturn.technolinator.events.PullRequestEvent;
import io.quarkus.logging.Log;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Tells which branches besides the default one are analyzed and uploaded to Dependency-Track as another version of the project of their repository:
 * <ul>
 *     <li>branches matching {@code app.branches.analyze.pattern}, on push</li>
 *     <li>head branches of pull-requests against the default branch, if {@code app.pull_requests.upload_to_dtrack.enabled}</li>
 * </ul>
 * Code of forks is never uploaded, as its branch names can't be trusted.
 */
@ApplicationScoped
public class BranchAnalysisConfig {

    /**
     * Nothing but the default branch is uploaded
     */
    public static final BranchAnalysisConfig DISABLED = new BranchAnalysisConfig(null, false, false);

    private final Pattern branchPattern;
    private final boolean uploadPullRequests;

    @Inject
    public BranchAnalysisConfig(
        @ConfigProperty(name = "app.branches.analyze.pattern")
        String branchPattern,
        @ConfigProperty(name = "app.pull_requests.upload_to_dtrack.enabled")
        boolean uploadPullRequests,
        @ConfigProperty(name = "app.always_use_version_or_commit_hash")
        boolean alwaysUseVersionOrCommitHash
    ) {
        this.branchPattern = compile(branchPattern);
        this.uploadPullRequests = uploadPullRequests;
        if (alwaysUseVersionOrCommitHash && enabled()) {
            // the versions of the projects need to be the names of the branches, to tell which of them are gone
            throw new IllegalStateException("Analysis of other branches than the default one (app.branches.analyze.pattern, app.pull_requests.upload_to_dtrack.enabled) " +
                "can't be combined with app.always_use_version_or_commit_hash");
        }
    }

    private static Pattern compile(String regex) {
        if (regex == null || regex.isBlank()) {
            return null;
        }
        try {
            return Pattern.compile(regex.strip());
        } catch (PatternSyntaxException e) {
            throw new IllegalStateException("Invalid branch pattern app.branches.analyze.pattern: " + e.getMessage(), e);
        }
    }

    /**
     * @return whether any other branch than the default one is uploaded
     */
    public boolean enabled() {
        return branchPattern != null || uploadPullRequests;
    }

    void warnWithoutHousekeeping(@Observes StartupEvent startup,
                                 @ConfigProperty(name = "app.housekeeping.enabled") boolean housekeeping,
                                 @ConfigProperty(name = "app.housekeeping.archive-deleted-branches.enabled") boolean archiveDeletedBranches) {
        if (enabled() && !(housekeeping && archiveDeletedBranches)) {
            Log.warn("Branches besides the default one are uploaded to Dependency-Track, but their versions are archived by the scheduled housekeeping only " +
                "(APP_HOUSEKEEPING_ENABLED, APP_HOUSEKEEPING_ARCHIVE_DELETED_BRANCHES_ENABLED), which is switched off. The versions of deleted branches stay active.");
        }
    }

    /**
     * @return whether the name of the branch matches the pattern of branches to analyze on push
     */
    public boolean matches(String branch) {
        return branchPattern != null && branchPattern.matcher(branch).matches();
    }

    /**
     * @return whether the event of a branch other than the default one is to be uploaded to Dependency-Track,
     * which includes the analysis of the pushes of matching branches, and the one of pull-requests against the default branch if configured.
     */
    public boolean uploads(Event event) {
        if (event.isDefaultBranch() || event.fromFork()) {
            return false;
        }
        if (matches(event.branch())) {
            return true;
        }
        return uploadPullRequests
            && event instanceof PullRequestEvent pullRequest
            && event.defaultBranch().equals(pullRequest.baseBranch());
    }
}
