package com.mediamarktsaturn.technolinator.sbom;

import com.github.tomakehurst.wiremock.client.WireMock;
import com.mediamarktsaturn.technolinator.CustomTestProfiles;
import com.mediamarktsaturn.technolinator.Result;
import com.mediamarktsaturn.technolinator.git.RepositoryDetails;
import io.quarkiverse.wiremock.devservice.ConnectWireMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.vertx.core.json.JsonObject;
import jakarta.inject.Inject;
import org.cyclonedx.model.Bom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static com.github.tomakehurst.wiremock.client.WireMock.aMultipart;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.mediamarktsaturn.technolinator.TestUtil.await;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * With branches besides the default one analyzed, the versions of the projects belong to them, so the upload of the default branch leaves them alone.
 */
@QuarkusTest
@ConnectWireMock
@TestProfile(CustomTestProfiles.BranchAnalysisEnabled.class)
class DependencyTrackClientBranchAnalysisTest {

    @Inject
    DependencyTrackClient cut;

    // Injected because of @ConnectWireMock
    WireMock wiremock;

    @BeforeEach
    void reset() {
        wiremock.resetRequests();
    }

    @Test
    void uploadOfTheDefaultBranchKeepsTheVersionsOfOtherBranches() {
        // Given
        var name = "default-branch-project";
        var version = "main";

        wiremock.register(
            post(urlEqualTo("/api/v1/bom"))
                .withMultipartRequestBody(aMultipart("projectName").withBody(equalTo(name)))
                .withMultipartRequestBody(aMultipart("isLatest").withBody(equalTo("true")))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                    .withBody(JsonObject.of("token", "default-token", "projectUuid", "default-uuid").encode()))
        );
        wiremock.register(
            get(urlPathEqualTo("/api/v1/project/concise"))
                .withQueryParam("name", equalTo(name))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                    .withBody("[{\"name\":\"" + name + "\",\"version\":\"release/1.0\",\"uuid\":\"release-uuid\"}]"))
        );
        wiremock.register(
            get(urlEqualTo("/api/v1/event/token/default-token"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody("{\"processing\":false}"))
        );
        wiremock.register(
            patch(urlEqualTo("/api/v1/project/default-uuid"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody("{}"))
        );
        wiremock.register(
            patch(urlEqualTo("/api/v1/project/release-uuid"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody("{}"))
        );

        var projectDetails = new RepositoryDetails(name, version, "default", "https://github.com/x/default", "git://github.com/x/default.git", List.of());

        // When
        var result = await(cut.uploadSBOM(projectDetails, new Bom(), name, Project.none(), Optional.of("1234567891011")));

        // Then
        assertThat(result).isInstanceOf(Result.Success.class);
        assertThat(wiremock.find(getRequestedFor(urlPathEqualTo("/api/v1/project/concise")))).isEmpty();
        assertThat(wiremock.find(com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor(urlEqualTo("/api/v1/project/release-uuid")))).isEmpty();
    }
}
