package com.mediamarktsaturn.technolinator.handler;

import com.github.tomakehurst.wiremock.client.WireMock;
import com.mediamarktsaturn.technolinator.Command;
import com.mediamarktsaturn.technolinator.events.ReleaseEvent;
import com.mediamarktsaturn.technolinator.git.TechnolinatorConfig;
import io.quarkiverse.wiremock.devservice.ConnectWireMock;
import io.quarkus.test.junit.QuarkusTest;
import io.vertx.core.json.JsonObject;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHEventPayload;
import org.kohsuke.github.GHRelease;
import org.kohsuke.github.GHRepository;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Optional;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.mediamarktsaturn.technolinator.TestUtil.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@QuarkusTest
@ConnectWireMock
class ReleaseHandlingTest {

    private static final String COMMIT = "7654321dklj34toasldfkaj";

    @Inject
    AnalysisProcessHandler cut;

    // Injected because of @ConnectWireMock
    WireMock wiremock;

    @BeforeEach
    void reset() {
        wiremock.resetRequests();
    }

    @Test
    void addsTheReleaseToTheProjectOfTheRepository() throws IOException {
        projectExists("release-plain");

        release("release-plain", Optional.empty());

        assertThat(patchOf("release-plain").getString("description")).isEqualTo("#7654321# v1.0 | The shop");
    }

    @Test
    void addsTheReleaseToTheProjectNamedByTheConfiguration() throws IOException {
        projectExists("release-named-awesomeProject");

        release("release-named", Optional.of(config("awesomeProject")));

        assertThat(patchOf("release-named-awesomeProject").getString("description")).isEqualTo("#7654321# v1.0 | The shop");
    }

    @Test
    void addsTheReleaseToTheOnlyModule() throws IOException {
        projectExists("release-single-backend");

        release("release-single", Optional.of(config(null, config("backend"))));

        assertThat(patchOf("release-single-backend").getString("description")).isEqualTo("#7654321# v1.0 | The shop");
    }

    @Test
    void addsTheReleaseToTheParentOfSeveralModules() throws IOException {
        projectExists("release-multi");

        release("release-multi", Optional.of(config(null, config("backend"), config("frontend"))));

        assertThat(patchOf("release-multi").getString("description")).isEqualTo("#7654321# v1.0 | The shop");
    }

    private void projectExists(String name) {
        wiremock.register(get(urlPathEqualTo("/api/v1/project/lookup"))
            .withQueryParam("name", equalTo(name))
            .withQueryParam("version", equalTo("main"))
            .willReturn(okJson("""
                {"name": "%1$s", "version": "main", "uuid": "uuid-of-%1$s", "description": "#7654321# The shop"}
                """.formatted(name))));
        wiremock.register(patch(urlPathEqualTo("/api/v1/project/uuid-of-" + name)).willReturn(okJson("{}")));
    }

    private JsonObject patchOf(String name) {
        var patches = wiremock.find(patchRequestedFor(urlMatching(".*")));
        assertThat(patches).hasSize(1);
        assertThat(patches.getFirst().getUrl()).isEqualTo("/api/v1/project/uuid-of-" + name);
        return new JsonObject(patches.getFirst().getBodyAsString());
    }

    private void release(String repoName, Optional<TechnolinatorConfig> config) throws IOException {
        var repository = mock(GHRepository.class);
        when(repository.getUrl()).thenReturn(URI.create("https://api.github.com/repos/acme/" + repoName).toURL());
        when(repository.getHtmlUrl()).thenReturn(URI.create("https://github.com/acme/" + repoName).toURL());
        when(repository.getGitTransportUrl()).thenReturn("git://github.com/acme/" + repoName + ".git");
        when(repository.getName()).thenReturn(repoName);
        when(repository.getOwnerName()).thenReturn("acme");
        when(repository.getDescription()).thenReturn("The shop");
        when(repository.listTopics()).thenReturn(List.of("java"));
        var release = mock(GHRelease.class);
        when(release.getTagName()).thenReturn("v1.0");
        when(release.getTargetCommitish()).thenReturn("main");
        var payload = mock(GHEventPayload.Release.class);
        when(payload.getRepository()).thenReturn(repository);
        when(payload.getRelease()).thenReturn(release);

        await(cut.onRelease(new ReleaseEvent(payload, config), new Command.Metadata("v1.0", "acme/" + repoName, "", Optional.of(COMMIT))));
    }

    private static TechnolinatorConfig config(String name, TechnolinatorConfig... modules) {
        return new TechnolinatorConfig(null, null, new TechnolinatorConfig.ProjectConfig(name), null, null, null, null, null, List.of(modules), null);
    }
}
