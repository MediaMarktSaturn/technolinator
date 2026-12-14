package com.mediamarktsaturn.technolinator.report;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.mediamarktsaturn.technolinator.os.ProcessFailedException;
import com.mediamarktsaturn.technolinator.sbom.CdxgenClient;
import org.cyclonedx.exception.ParseException;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeoutException;
import java.util.function.UnaryOperator;

import static com.mediamarktsaturn.technolinator.report.FailureKind.INFRASTRUCTURE;
import static com.mediamarktsaturn.technolinator.report.FailureKind.REPO_ACTIONABLE;
import static com.mediamarktsaturn.technolinator.report.FailureKind.TIMEOUT;

/**
 * Decides who is responsible for a failure, by the stage of the analysis it happened in and the kind of the failure only.
 * The output of the failed tools is not interpreted, and never shown apart from the log excerpt.
 * It is only looked at to tell whether a failure is the same as the one before, see {@link Classification#errorHash()}.
 */
public final class FailureClassifier {

    /**
     * @param tool      what failed: the command run by Technolinator ({@code cdxgen}, {@code prepare}), or the part of the analysis
     * @param note      what Technolinator knows about the failure itself, without looking into any tool output; may be empty
     * @param errorHash identifies the cause of the failure, independent of paths, numbers and timestamps
     */
    public record Classification(
        FailureKind kind,
        String tool,
        String note,
        String errorHash
    ) {
    }

    static final String CDXGEN = "cdxgen";
    static final String PREPARE = "prepare";

    private FailureClassifier() {
        // utility
    }

    public static Classification classify(FailureStage stage, Throwable cause) {
        return classify(stage, cause, UnaryOperator.identity());
    }

    /**
     * @param redaction applied to the output of failed processes before anything is derived from it, so that secrets never get hashed
     */
    public static Classification classify(FailureStage stage, Throwable cause, UnaryOperator<List<String>> redaction) {
        return switch (stage) {
            case CHECKOUT -> infrastructure("git", cause);
            case UPLOAD -> infrastructure("dependency-track", cause);
            case SBOM_GENERATION -> classifySbomGeneration(cause, redaction);
            // the report is created from the SBOM by Technolinator's own tooling, nothing the repository can fix
            case VULNERABILITY_REPORT -> infrastructure(reportTool(cause), cause);
        };
    }

    private static String reportTool(Throwable cause) {
        if (cause instanceof ProcessFailedException process && process.command() != null && !process.command().isBlank()) {
            return process.command().strip().split("\\s+", 2)[0];
        }
        return "vulnerability-report";
    }

    private static Classification classifySbomGeneration(Throwable cause, UnaryOperator<List<String>> redaction) {
        if (cause instanceof ProcessFailedException process) {
            return classifyProcess(process, LogExcerpter.cleanLines(process.outputLines(), redaction));
        }
        if (cause instanceof TimeoutException || cause instanceof io.smallrye.mutiny.TimeoutException) {
            return new Classification(TIMEOUT, "technolinator", "The analysis did not finish in time.", hash("technolinator|timeout"));
        }
        if (cause instanceof ParseException || cause instanceof JsonProcessingException) {
            return new Classification(REPO_ACTIONABLE, CDXGEN, "cdxgen created an SBOM which couldn't be read.", hash(CDXGEN + "|unreadable sbom"));
        }
        return infrastructure("technolinator", cause);
    }

    private static Classification infrastructure(String tool, Throwable cause) {
        var message = cause == null ? "" : cause.getClass().getSimpleName() + ": " + firstLine(cause.getMessage());
        return new Classification(INFRASTRUCTURE, tool, "", hash(tool + "|" + normalize(message)));
    }

    private static Classification classifyProcess(ProcessFailedException failure, List<String> lines) {
        var tool = CdxgenClient.PREPARE_COMMAND.equals(failure.command()) ? PREPARE : CDXGEN;
        var errorLine = LogExcerpter.firstErrorLine(lines);
        var hashSource = errorLine.isEmpty() ? "no error line" : errorLine;
        return new Classification(REPO_ACTIONABLE, tool, "", hash(tool + "|" + normalize(hashSource)));
    }

    /**
     * Makes error lines comparable across runs: no numbers, hashes, or varying whitespace.
     */
    static String normalize(String line) {
        return line.toLowerCase(Locale.ROOT)
            .replaceAll("[0-9a-f]{7,}", "#")
            .replaceAll("\\d+", "#")
            .replaceAll("\\s+", " ")
            .strip();
    }

    static String hash(String value) {
        return FailureReport.sha256Hex(value).substring(0, 8);
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "";
        }
        var line = message.lines().findFirst().orElse("").strip();
        return line.length() > 200 ? line.substring(0, 200) + " [...]" : line;
    }
}
