package com.mediamarktsaturn.technolinator.report;

/**
 * The step of the analysis pipeline a failure occurred in.
 */
public enum FailureStage {
    CHECKOUT,
    SBOM_GENERATION,
    UPLOAD,

    /**
     * The report couldn't be created from the SBOM by Technolinator's own tooling, nothing the repository can fix.
     */
    VULNERABILITY_REPORT
}
