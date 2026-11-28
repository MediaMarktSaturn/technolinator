package com.mediamarktsaturn.technolinator.housekeeping;

import com.mediamarktsaturn.technolinator.housekeeping.HousekeepingWorker.Feature;
import com.mediamarktsaturn.technolinator.sbom.DependencyTrackClient;
import com.mediamarktsaturn.technolinator.sbom.DependencyTrackProject;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.smallrye.mutiny.Uni;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHBranch;
import org.kohsuke.github.GHFileNotFoundException;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.GitHub;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static com.mediamarktsaturn.technolinator.housekeeping.HousekeepingTestData.currentStates;
import static com.mediamarktsaturn.technolinator.housekeeping.HousekeepingTestData.known;
import static com.mediamarktsaturn.technolinator.housekeeping.HousekeepingTestData.project;
import static com.mediamarktsaturn.technolinator.housekeeping.HousekeepingTestData.repo;
import static com.mediamarktsaturn.technolinator.housekeeping.HousekeepingTestData.withVersion;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HousekeepingDeletedBranchesTest {

    private static final Instant STARTED = Instant.parse("2026-01-01T02:00:00Z");
    private static final HousekeepingRun RUN = new HousekeepingRun("run-1", STARTED, false);
    private static final HousekeepingRun DRY_RUN = new HousekeepingRun("run-2", STARTED, true);

    private DependencyTrackClient dtrack;
    private GitHubInstallationClient installation;
    private GHRepository github;
    private SimpleMeterRegistry meters;
    private Map<String, DependencyTrackProject> current;

    @BeforeEach
    void setUp() throws IOException {
        dtrack = mock(DependencyTrackClient.class);
        installation = mock(GitHubInstallationClient.class);
        github = mock(GHRepository.class);
        meters = new SimpleMeterRegistry();
        current = currentStates(dtrack);
        when(dtrack.archiveProject(anyString())).thenReturn(Uni.createFrom().item(true));
        var client = mock(GitHub.class);
        when(installation.current()).thenReturn(client);
        when(client.getRepository("org/app")).thenReturn(github);
        when(github.getBranch("feature/alive")).thenReturn(mock(GHBranch.class));
        when(github.getBranch("feature/gone")).thenThrow(new GHFileNotFoundException("not found"));
        when(github.getBranch("feature/unknown")).thenThrow(new IOException("GitHub is down"));
    }

    private HousekeepingWorker worker(int maxPerRun) {
        var worker = new HousekeepingWorker(dtrack, mock(GitHubRepositoryTopics.class), mock(GitHubRepositoryConfig.class), meters,
            new HousekeepingWorker.Settings(Duration.ofSeconds(10), Feature.off(), Feature.off(), Feature.off(), Feature.off(), Feature.off(), Feature.off(),
                Feature.on(maxPerRun)));
        worker.begin(RUN);
        worker.begin(DRY_RUN);
        return worker;
    }

    private HousekeepingUnit unit(HousekeepingRun run) {
        var repository = repo("org", "app", false, "main");
        var withInstallation = new GitHubRepo(repository.reference(), repository.name(), repository.fullName(), repository.htmlUrl(), repository.gitUrl(),
            false, "main", null, installation);
        return known(current, HousekeepingUnit.of(run, withInstallation, List.of(
            project("main", "app", "org", "app"),
            withVersion(project("alive", "app", "org", "app"), "feature/alive"),
            withVersion(project("gone", "app", "org", "app"), "feature/gone"),
            withVersion(project("unknown", "app", "org", "app"), "feature/unknown"))));
    }

    @Test
    void archivesTheVersionsOfBranchesGitHubDoesNotKnowAnymore() {
        var success = worker(10).process(unit(RUN)).await().atMost(Duration.ofSeconds(10));

        assertThat(success).isTrue();
        verify(dtrack).archiveProject("gone");
        verify(dtrack, never()).archiveProject("main");
        verify(dtrack, never()).archiveProject("alive");
        // not knowing is no reason to archive
        verify(dtrack, never()).archiveProject("unknown");
    }

    @Test
    void looksUpBranchesThatCantBeRequestedDirectlyInTheListing() throws IOException {
        var listed = new java.util.HashMap<String, GHBranch>();
        listed.put("feature/#1-alive", mock(GHBranch.class));
        when(github.getBranches()).thenReturn(listed);
        var repository = repo("org", "app", false, "main");
        var withInstallation = new GitHubRepo(repository.reference(), repository.name(), repository.fullName(), repository.htmlUrl(), repository.gitUrl(),
            false, "main", null, installation);
        var unit = known(current, HousekeepingUnit.of(RUN, withInstallation, List.of(
            project("main", "app", "org", "app"),
            withVersion(project("hash-alive", "app", "org", "app"), "feature/#1-alive"),
            withVersion(project("hash-gone", "app", "org", "app"), "feature/#2-gone"))));

        var success = worker(10).process(unit).await().atMost(Duration.ofSeconds(10));

        assertThat(success).isTrue();
        verify(github, never()).getBranch("feature/#1-alive");
        verify(dtrack).archiveProject("hash-gone");
        verify(dtrack, never()).archiveProject("hash-alive");
    }

    @Test
    void honorsTheLimitStrictly() {
        var success = worker(0).process(unit(RUN)).await().atMost(Duration.ofSeconds(10));

        assertThat(success).isTrue();
        verify(dtrack, never()).archiveProject(anyString());
    }

    @Test
    void dryRunOnlyLogs() {
        var success = worker(10).process(unit(DRY_RUN)).await().atMost(Duration.ofSeconds(10));

        assertThat(success).isTrue();
        verify(dtrack, never()).archiveProject(anyString());
    }

    @Test
    void doesNothingIfSwitchedOff() {
        var off = new HousekeepingWorker(dtrack, mock(GitHubRepositoryTopics.class), mock(GitHubRepositoryConfig.class), meters,
            new HousekeepingWorker.Settings(Duration.ofSeconds(10), Feature.off(), Feature.off(), Feature.off(), Feature.off(), Feature.off(), Feature.off(), Feature.off()));

        assertThat(off.enabled()).isFalse();
        assertThat(worker(10).enabledActions()).containsExactly(HousekeepingWorker.SYNC_PROJECT_STATES);
    }
}
