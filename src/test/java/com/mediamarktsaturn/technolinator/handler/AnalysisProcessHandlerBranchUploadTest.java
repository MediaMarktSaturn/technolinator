package com.mediamarktsaturn.technolinator.handler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mediamarktsaturn.technolinator.Command;
import com.mediamarktsaturn.technolinator.Result;
import com.mediamarktsaturn.technolinator.events.Event;
import com.mediamarktsaturn.technolinator.events.PullRequestEvent;
import com.mediamarktsaturn.technolinator.events.PushEvent;
import com.mediamarktsaturn.technolinator.git.BranchAnalysisConfig;
import com.mediamarktsaturn.technolinator.git.RepositoryDetails;
import com.mediamarktsaturn.technolinator.sbom.CdxgenClient.SBOMGenerationResult;
import com.mediamarktsaturn.technolinator.sbom.DependencyTrackClient;
import com.mediamarktsaturn.technolinator.sbom.Project;
import com.mediamarktsaturn.technolinator.sbom.SbomqsClient;
import io.smallrye.mutiny.Uni;
import org.cyclonedx.model.Bom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHCommitPointer;
import org.kohsuke.github.GHEventPayload;
import org.kohsuke.github.GHPullRequest;
import org.kohsuke.github.GHRepository;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static com.mediamarktsaturn.technolinator.TestUtil.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Which analyses are uploaded to Dependency-Track, and how
 */
class AnalysisProcessHandlerBranchUploadTest {

    private static final Project UPLOADED = Project.available("http://dtrack/projects/1", "1", Optional.empty());

    private DependencyTrackClient dtrack;
    private GHRepository repository;
    private final Command.Metadata metadata = new Command.Metadata("ref", "acme/shop", "trace", Optional.of("c0ffee1234"));
    private final RepositoryDetails details = new RepositoryDetails("shop", "branch", "The shop", "https://github.com/acme/shop", "git://github.com/acme/shop.git", List.of());

    @BeforeEach
    void setUp() {
        dtrack = mock(DependencyTrackClient.class);
        when(dtrack.uploadSBOM(any(), any(), anyString(), any(), any())).thenReturn(Uni.createFrom().item(Result.success(UPLOADED)));
        when(dtrack.uploadBranchSBOM(any(), any(), anyString(), any())).thenReturn(Uni.createFrom().item(Result.success(UPLOADED)));
        when(dtrack.createOrUpdateParentProject(any(), any())).thenReturn(Uni.createFrom().item(Result.success(UPLOADED)));

        repository = mock(GHRepository.class);
        when(repository.getDefaultBranch()).thenReturn("main");
        when(repository.getFullName()).thenReturn("acme/shop");
    }

    private AnalysisProcessHandler handler(BranchAnalysisConfig branches) {
        var sbomqs = mock(SbomqsClient.class);
        when(sbomqs.calculateQualityScore(any())).thenReturn(Uni.createFrom().item(Result.failure(new IllegalStateException("no sbomqs"))));
        return new AnalysisProcessHandler(null, null, dtrack, sbomqs, null, null, new ObjectMapper(),
            false, false, "https://dtrack.example.com", true, "", true, true, true, "high", branches);
    }

    private static List<Result<SBOMGenerationResult>> sboms(String... projects) {
        return java.util.Arrays.stream(projects)
            .<Result<SBOMGenerationResult>>map(project -> Result.success(new SBOMGenerationResult.Yield(new Bom(), List.of(), Path.of("bom.json"), project)))
            .toList();
    }

    private PushEvent push(String branch) {
        return new PushEvent(repository, "refs/heads/" + branch, "c0ffee1234", Optional.empty());
    }

    private PullRequestEvent pullRequest(String head, String base, boolean fromFork) {
        var headPointer = mock(GHCommitPointer.class);
        when(headPointer.getRef()).thenReturn(head);
        var headRepository = fromFork ? mock(GHRepository.class) : repository;
        if (fromFork) {
            when(headRepository.getFullName()).thenReturn("fork/shop");
        }
        when(headPointer.getRepository()).thenReturn(headRepository);
        var basePointer = mock(GHCommitPointer.class);
        when(basePointer.getRef()).thenReturn(base);
        var pr = mock(GHPullRequest.class);
        when(pr.getHead()).thenReturn(headPointer);
        when(pr.getBase()).thenReturn(basePointer);
        var payload = mock(GHEventPayload.PullRequest.class);
        when(payload.getRepository()).thenReturn(repository);
        when(payload.getPullRequest()).thenReturn(pr);
        return new PullRequestEvent(payload, Optional.empty());
    }

    private void handle(AnalysisProcessHandler handler, Event event, List<Result<SBOMGenerationResult>> sboms) {
        await(handler.handleDependencyTrack(event, details, sboms, metadata));
    }

    @Test
    void multiModuleRepositoryLinksToItsParentProject() {
        var parent = Project.available("http://dtrack/projects/parent", "parent", Optional.empty());
        when(dtrack.createOrUpdateParentProject(any(), any())).thenReturn(Uni.createFrom().item(Result.success(parent)));
        when(dtrack.uploadSBOM(any(), any(), eq("shop-api"), any(), any()))
            .thenReturn(Uni.createFrom().item(Result.success(Project.available("http://dtrack/projects/2", "2", Optional.empty()))));

        var result = await(handler(BranchAnalysisConfig.DISABLED).handleDependencyTrack(push("main"), details, sboms("shop-web", "shop-api"), metadata));

        assertThat(result).isEqualTo(Result.success(Project.list("http://dtrack/projects/parent", List.of("1", "2"))));
    }

    @Test
    void multiModuleRepositoryLinksToTheSearchWithoutParentProject() {
        when(dtrack.createOrUpdateParentProject(any(), any())).thenReturn(Uni.createFrom().item(Result.success(Project.none())));
        when(dtrack.uploadSBOM(any(), any(), eq("shop-api"), any(), any()))
            .thenReturn(Uni.createFrom().item(Result.success(Project.available("http://dtrack/projects/2", "2", Optional.empty()))));

        var result = await(handler(BranchAnalysisConfig.DISABLED).handleDependencyTrack(push("main"), details, sboms("shop-web", "shop-api"), metadata));

        assertThat(result).isEqualTo(Result.success(Project.list("https://dtrack.example.com/projects?searchText=shop", List.of("1", "2"))));
    }

    @Test
    void defaultBranchReplacesTheOtherVersions() {
        var handler = handler(new BranchAnalysisConfig("release/.*", false, false));

        handle(handler, push("main"), sboms("shop"));

        verify(dtrack).uploadSBOM(any(), any(), eq("shop"), any(), eq(Optional.of("c0ffee1234")));
        verify(dtrack, never()).uploadBranchSBOM(any(), any(), anyString(), any());
    }

    @Test
    void matchingBranchIsUploadedAsVersionWithoutParent() {
        var handler = handler(new BranchAnalysisConfig("release/.*|develop", false, false));

        // several modules, which are grouped by a parent project for the default branch only
        handle(handler, push("release/1.0"), sboms("shop-api", "shop-web"));

        verify(dtrack).uploadBranchSBOM(any(), any(), eq("shop-api"), eq(Optional.of("c0ffee1234")));
        verify(dtrack).uploadBranchSBOM(any(), any(), eq("shop-web"), eq(Optional.of("c0ffee1234")));
        verify(dtrack, never()).uploadSBOM(any(), any(), anyString(), any(), any());
        verify(dtrack, never()).createOrUpdateParentProject(any(), any());
    }

    @Test
    void otherBranchIsNotUploaded() {
        var handler = handler(new BranchAnalysisConfig("release/.*", false, false));

        var result = await(handler.handleDependencyTrack(push("feature/x"), details, sboms("shop"), metadata));

        assertThat(result).isEqualTo(Result.success(Project.none()));
        verifyNoInteractions(dtrack);
    }

    @Test
    void pullRequestAgainstTheDefaultBranchIsUploadedIfConfigured() {
        var handler = handler(new BranchAnalysisConfig("", true, false));

        handle(handler, pullRequest("feature/x", "main", false), sboms("shop"));

        verify(dtrack).uploadBranchSBOM(any(), any(), eq("shop"), any());
        verify(dtrack, never()).uploadSBOM(any(), any(), anyString(), any(), any());
    }

    @Test
    void pullRequestIsNotUploadedIfNotConfigured() {
        var handler = handler(new BranchAnalysisConfig("", false, false));

        handle(handler, pullRequest("feature/x", "main", false), sboms("shop"));

        verifyNoInteractions(dtrack);
    }

    @Test
    void pullRequestAgainstOtherBranchesIsNotUploaded() {
        var handler = handler(new BranchAnalysisConfig("", true, false));

        handle(handler, pullRequest("feature/x", "release/1.0", false), sboms("shop"));

        verifyNoInteractions(dtrack);
    }

    @Test
    void pullRequestOfBranchMatchingThePatternIsUploadedWhateverItsBase() {
        var handler = handler(new BranchAnalysisConfig("release/.*", false, false));

        handle(handler, pullRequest("release/2.0", "release/1.0", false), sboms("shop"));

        verify(dtrack).uploadBranchSBOM(any(), any(), eq("shop"), any());
    }

    @Test
    void pullRequestsOfForksAreNeverUploaded() {
        var handler = handler(new BranchAnalysisConfig("release/.*", true, false));

        handle(handler, pullRequest("feature/x", "main", true), sboms("shop"));
        handle(handler, pullRequest("release/2.0", "main", true), sboms("shop"));
        // a fork's default branch isn't the one of the repository
        handle(handler, pullRequest("main", "main", true), sboms("shop"));

        verifyNoInteractions(dtrack);
    }
}
