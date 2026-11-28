package com.mediamarktsaturn.technolinator.handler;

import com.mediamarktsaturn.technolinator.Result;
import com.mediamarktsaturn.technolinator.sbom.Project;
import com.mediamarktsaturn.technolinator.sbom.VulnerabilitySummary;

import java.util.Optional;

/**
 * What the analysis of a push or a pull-request yielded.
 *
 * @param project         the Dependency-Track project(s) the SBOM(s) ended up in, which are none for pull-requests
 * @param vulnerabilities the number of vulnerabilities per severity, as the analyzer publishes them. A failure if they can't be told,
 *                        e.g. because the SBOM creation or the analyzer failed. Empty if they were not looked at, because the commit status doesn't ask for them
 * @param statusIssueUrl  link to the status issue telling about the failure of the analysis of the default branch, empty if there is none
 */
public record AnalysisOutcome(
    Result<Project> project,
    Optional<Result<VulnerabilitySummary>> vulnerabilities,
    Optional<String> statusIssueUrl
) {

    public AnalysisOutcome(Result<Project> project, Optional<Result<VulnerabilitySummary>> vulnerabilities) {
        this(project, vulnerabilities, Optional.empty());
    }

    public static AnalysisOutcome withoutVulnerabilities(Result<Project> project) {
        return new AnalysisOutcome(project, Optional.empty());
    }
}
