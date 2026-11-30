package com.mediamarktsaturn.technolinator.sbom;

import com.mediamarktsaturn.technolinator.Command;
import com.mediamarktsaturn.technolinator.git.TechnolinatorConfig;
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
        var cmd = new CdxgenClient.SbomCreationCommand(dir, "shop", "false", Map.of("GITHUB_TOKEN", "secret"), List.of(".github", "mvnw"));
        var env = Map.of("PATH", System.getenv("PATH"), "GITHUB_TOKEN", "secret");

        var result = await(CdxgenClient.generateSbom(cmd, metadata, env));

        assertThat(result).isInstanceOfSatisfying(ProcessHandler.ProcessResult.Failure.class, failure ->
            assertThat(failure.cause()).isInstanceOfSatisfying(ProcessFailedException.class, pfe -> {
                assertThat(pfe.environment()).isEqualTo(Map.of("GITHUB_TOKEN", "secret"));
                assertThat(pfe.excludes()).containsExactly(".github", "mvnw");
                assertThat(pfe.command()).isEqualTo("false");
                assertThat(pfe.prepareScript()).isNull();
            }));
    }

    @Test
    void failedRunKnowsThePrepareScriptItRanAfter() {
        var cmd = new CdxgenClient.SbomCreationCommand(dir, "shop", "false", Map.of(), List.of(), "", new TechnolinatorConfig.PrepareConfig("echo hi"));

        var result = await(CdxgenClient.generateSbom(cmd, metadata, Map.of("PATH", System.getenv("PATH"))));

        assertThat(result).isInstanceOfSatisfying(ProcessHandler.ProcessResult.Failure.class, failure ->
            assertThat(failure.cause()).isInstanceOfSatisfying(ProcessFailedException.class, pfe ->
                assertThat(pfe.prepareScript()).isEqualTo("echo hi")));
    }

    @Test
    void onlyWhatTechnolinatorSetsIsPassedOn() {
        var parent = Map.of("PATH", "/usr/bin", "JAVA_HOME", "/jdk25", "JAVA8_HOME", "/jdk8", "SECRET_STUFF", "x");
        var explicit = Map.of("JAVA_HOME", "/jdk8", "MVN_ARGS", "-B");
        var env = Map.of("PATH", "/usr/bin", "JAVA_HOME", "/jdk8", "JAVA8_HOME", "/jdk8", "MVN_ARGS", "-B", "FROM_PREPARE", "1");

        var passed = CdxgenClient.passedEnvironment(parent, List.of(), explicit, env);

        assertThat(passed).containsOnly(Map.entry("JAVA_HOME", "/jdk8"), Map.entry("MVN_ARGS", "-B"), Map.entry("FROM_PREPARE", "1"));
    }

    @Test
    void successfulRunIsLeftAlone() {
        var cmd = new CdxgenClient.SbomCreationCommand(dir, "shop", "true", Map.of(), List.of());

        var result = await(CdxgenClient.generateSbom(cmd, metadata, Map.of("PATH", System.getenv("PATH"))));

        assertThat(result).isInstanceOf(ProcessHandler.ProcessResult.Success.class);
    }
}
