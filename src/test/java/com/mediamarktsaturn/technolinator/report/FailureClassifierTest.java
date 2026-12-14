package com.mediamarktsaturn.technolinator.report;

import com.mediamarktsaturn.technolinator.os.ProcessFailedException;
import com.mediamarktsaturn.technolinator.sbom.CdxgenClient;
import org.cyclonedx.exception.ParseException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class FailureClassifierTest {

    private static FailureClassifier.Classification classify(Integer exit, String... lines) {
        return FailureClassifier.classify(FailureStage.SBOM_GENERATION, new ProcessFailedException("cdxgen -o bom.json", exit, List.of(lines)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "[ERROR] Failed to execute goal on project foo: Could not resolve dependencies for project foo:jar:1.0",
        "FAILURE: Build failed with an exception.",
        "npm ERR! code E404",
        "network request timed out",
        "Exception in thread \"main\" java.lang.OutOfMemoryError: Java heap space"
    })
    void outputOfFailedToolsIsNotInterpreted(String line) {
        var result = classify(1, "[INFO] mvn", line);

        assertThat(result.tool()).isEqualTo("cdxgen");
        assertThat(result.kind()).isEqualTo(FailureKind.REPO_ACTIONABLE);
        assertThat(result.note()).isEmpty();
        assertThat(result.errorHash()).hasSize(8);
    }

    @Test
    void failingPrepareScriptIsAttributedToPrepare() {
        var failure = new ProcessFailedException(CdxgenClient.PREPARE_COMMAND, 3, List.of("+ ./generate.sh", "generate.sh: line 4: protoc: command not found"));

        var result = FailureClassifier.classify(FailureStage.SBOM_GENERATION, failure);

        assertThat(result.tool()).isEqualTo("prepare");
        assertThat(result.kind()).isEqualTo(FailureKind.REPO_ACTIONABLE);
    }

    @Test
    void sameCauseHasTheSameHashDespiteVaryingDetails() {
        var first = classify(1, "[ERROR] Could not resolve dependencies at 1234 abcdef123456 for foo");
        var second = classify(1, "[ERROR] Could not resolve dependencies at 99 fedcba654321 for foo");
        var other = classify(1, "[ERROR] Could not resolve dependencies at 99 for bar");

        assertThat(first.errorHash()).isEqualTo(second.errorHash()).isNotEqualTo(other.errorHash());
    }

    @Test
    void dependencyTreesAreNoErrorsOfTheHash() {
        var withTree = classify(1, "+--- org.apache.maven:maven-core:3.9.6", "|    \\--- io.arrow-kt:arrow-exception-utils:2.2.2.1", "Unexpected Exception while resolving");
        var withoutTree = classify(1, "Unexpected Exception while resolving");

        assertThat(withTree.errorHash()).isEqualTo(withoutTree.errorHash());
    }

    @Test
    void failureWithoutErrorLineIsIdentifiedByTheFailedTool() {
        assertThat(classify(1, "something happened").errorHash()).isEqualTo(classify(2, "bye").errorHash());
    }

    @Test
    void secretsAreRedactedBeforeTheyAreHashed() {
        var redactor = new SecretRedactor(List.of());
        var first = classifyRedacted(redactor, "[ERROR] unknown failure token=aaaaaaaa1");
        var second = classifyRedacted(redactor, "[ERROR] unknown failure token=bbbbbbbb2");

        assertThat(first.errorHash()).isEqualTo(second.errorHash());
    }

    private static FailureClassifier.Classification classifyRedacted(SecretRedactor redactor, String... lines) {
        return FailureClassifier.classify(FailureStage.SBOM_GENERATION,
            new ProcessFailedException("cdxgen -o bom.json", 1, List.of(lines)), redactor::redactLines);
    }

    @Test
    void checkoutAndUploadFailuresAreInfrastructure() {
        assertThat(FailureClassifier.classify(FailureStage.CHECKOUT, new IOException("boom")).kind()).isEqualTo(FailureKind.INFRASTRUCTURE);
        assertThat(FailureClassifier.classify(FailureStage.UPLOAD, new IOException("boom")).kind()).isEqualTo(FailureKind.INFRASTRUCTURE);
    }

    @Test
    void vulnerabilityReportFailuresAreInfrastructureOfTheFailingTool() {
        var result = FailureClassifier.classify(FailureStage.VULNERABILITY_REPORT,
            new ProcessFailedException("depscan --no-banner --bom sbom.json", 1, List.of("TypeError: boom")));

        assertThat(result.kind()).isEqualTo(FailureKind.INFRASTRUCTURE);
        assertThat(result.tool()).isEqualTo("depscan");
    }

    @Test
    void unknownExceptionsAreInfrastructure() {
        var result = FailureClassifier.classify(FailureStage.SBOM_GENERATION, new IllegalStateException("bug"));

        assertThat(result.kind()).isEqualTo(FailureKind.INFRASTRUCTURE);
    }

    @Test
    void unreadableSbomIsActionable() {
        var result = FailureClassifier.classify(FailureStage.SBOM_GENERATION, new ParseException("invalid json"));

        assertThat(result.kind()).isEqualTo(FailureKind.REPO_ACTIONABLE);
        assertThat(result.tool()).isEqualTo("cdxgen");
        assertThat(result.note()).contains("couldn't be read").doesNotContain("invalid json");
    }

    @Test
    void mutinyTimeoutIsATimeout() {
        var result = FailureClassifier.classify(FailureStage.SBOM_GENERATION, new io.smallrye.mutiny.TimeoutException());

        assertThat(result.kind()).isEqualTo(FailureKind.TIMEOUT);
        assertThat(result.note()).isEqualTo("The analysis did not finish in time.");
    }
}
