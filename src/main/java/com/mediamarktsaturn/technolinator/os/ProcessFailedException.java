package com.mediamarktsaturn.technolinator.os;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A process exited with a non-zero status. Carries the combined stdout/stderr output, so that
 * the reason of the failure can be reported later on.
 * <p>
 * The output is deliberately not part of the exception message, as the message ends up in logs.
 */
public class ProcessFailedException extends Exception {

    private final String command;
    private final Integer exitCode;
    private final List<String> outputLines;
    private final String projectName;
    private final String location;
    private final List<String> notes;
    private final Map<String, String> environment;
    private final List<String> excludes;
    private final String prepareScript;

    public ProcessFailedException(String command, Integer exitCode, List<String> outputLines) {
        this(command, exitCode, outputLines, null);
    }

    public ProcessFailedException(String command, Integer exitCode, List<String> outputLines, String projectName) {
        this(command, exitCode, outputLines, projectName, null);
    }

    public ProcessFailedException(String command, Integer exitCode, List<String> outputLines, String projectName, String location) {
        this(command, exitCode, outputLines, projectName, location, List.of(), Map.of(), List.of(), null);
    }

    private ProcessFailedException(String command, Integer exitCode, List<String> outputLines, String projectName, String location,
                                   List<String> notes, Map<String, String> environment, List<String> excludes, String prepareScript) {
        super(command + " exited with " + exitCode);
        this.command = command;
        this.exitCode = exitCode;
        this.outputLines = List.copyOf(outputLines);
        this.projectName = projectName;
        this.location = location;
        this.notes = List.copyOf(notes);
        this.environment = Map.copyOf(environment);
        this.excludes = List.copyOf(excludes);
        this.prepareScript = prepareScript;
    }

    public String command() {
        return command;
    }

    public Integer exitCode() {
        return exitCode;
    }

    /**
     * @return stdout and stderr in the order they were written
     */
    public List<String> outputLines() {
        return outputLines;
    }

    /**
     * @return the name of the project the failed command was analysing, if known
     */
    public String projectName() {
        return projectName;
    }

    /**
     * @return the folder the failed command was analysing, relative to the repository root, empty for the root itself; null if unknown
     */
    public String location() {
        return location;
    }

    /**
     * @return remarks of Technolinator that help to understand the failure, e.g. that a preparation of the analysis was skipped
     */
    public List<String> notes() {
        return notes;
    }

    /**
     * @return the environment Technolinator passed to the failed command, <b>including secrets</b>; empty if unknown.
     * Must be masked before it's shown anywhere.
     */
    public Map<String, String> environment() {
        return environment;
    }

    /**
     * @return the files and folders removed from the analysed folder before the command ran, relative to it; empty if unknown
     */
    public List<String> excludes() {
        return excludes;
    }

    /**
     * @return the content of the {@code prepare} script that ran ahead of the command, null if there was none
     */
    public String prepareScript() {
        return prepareScript;
    }

    public ProcessFailedException withProjectName(String projectName) {
        return new ProcessFailedException(command, exitCode, outputLines, projectName, location, notes, environment, excludes, prepareScript);
    }

    public ProcessFailedException withProject(String projectName, String location) {
        return new ProcessFailedException(command, exitCode, outputLines, projectName, location, notes, environment, excludes, prepareScript);
    }

    public ProcessFailedException withNote(String note) {
        var all = new ArrayList<>(notes);
        all.add(note);
        return new ProcessFailedException(command, exitCode, outputLines, projectName, location, all, environment, excludes, prepareScript);
    }

    /**
     * @param environment   the environment Technolinator passed to the command, <b>including secrets</b>
     * @param excludes      what was removed from the analysed folder beforehand
     * @param prepareScript the content of the {@code prepare} script that ran beforehand, null if there was none
     */
    public ProcessFailedException withReproduction(Map<String, String> environment, List<String> excludes, String prepareScript) {
        return new ProcessFailedException(command, exitCode, outputLines, projectName, location, notes, environment, excludes, prepareScript);
    }

    public ProcessFailedException withReproduction(Map<String, String> environment, List<String> excludes) {
        return withReproduction(environment, excludes, null);
    }

    /**
     * @return the same failure, but attributed to another command
     */
    public ProcessFailedException withCommand(String command) {
        return new ProcessFailedException(command, exitCode, outputLines, projectName, location, notes, environment, excludes, prepareScript);
    }
}
