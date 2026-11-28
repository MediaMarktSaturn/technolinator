package com.mediamarktsaturn.technolinator.sbom;

import com.mediamarktsaturn.technolinator.Command;
import com.mediamarktsaturn.technolinator.os.ProcessFailedException;
import com.mediamarktsaturn.technolinator.os.ProcessHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.mediamarktsaturn.technolinator.TestUtil.await;
import static org.assertj.core.api.Assertions.assertThat;

class CdxgenClientFailureEnvironmentTest {

    @TempDir
    Path dir;

    private final Command.Metadata metadata = new Command.Metadata("refs/heads/main", "acme/shop", "trace", Optional.empty());

    @Test
    void failedRunKnowsTheEnvironmentAndExcludesItRanWith() {
        var cmd = new CdxgenClient.SbomCreationCommand(dir, "shop", "false", Map.of(), List.of(".github", "mvnw"));
        var env = Map.of("PATH", System.getenv("PATH"), "GITHUB_TOKEN", "secret");

        var result = await(CdxgenClient.generateSbom(cmd, metadata, env));

        assertThat(result).isInstanceOfSatisfying(ProcessHandler.ProcessResult.Failure.class, failure ->
            assertThat(failure.cause()).isInstanceOfSatisfying(ProcessFailedException.class, pfe -> {
                assertThat(pfe.environment()).isEqualTo(env);
                assertThat(pfe.excludes()).containsExactly(".github", "mvnw");
                assertThat(pfe.command()).isEqualTo("false");
            }));
    }

    @Test
    void successfulRunIsLeftAlone() {
        var cmd = new CdxgenClient.SbomCreationCommand(dir, "shop", "true", Map.of(), List.of());

        var result = await(CdxgenClient.generateSbom(cmd, metadata, Map.of("PATH", System.getenv("PATH"))));

        assertThat(result).isInstanceOf(ProcessHandler.ProcessResult.Success.class);
    }
}
