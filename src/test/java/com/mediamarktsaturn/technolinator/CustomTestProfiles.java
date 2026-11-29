package com.mediamarktsaturn.technolinator;

import io.quarkus.test.junit.QuarkusTestProfile;

import java.util.Collections;
import java.util.Map;

public class CustomTestProfiles {

    public static class AllowedEnvSubstitutions implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Collections.singletonMap("app.allowed_env_substitutions", "substitution.1,substitution.2");
        }
    }

    public static class EmptyAllowedEnvSubstitutions implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Collections.singletonMap("app.allowed_env_substitutions", "   ");
        }
    }

    public static class CommitStatusWriteDisabled implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Collections.singletonMap("app.commit_status_write.enabled", "false");
        }
    }

    public static class VulnerabilityThresholdHigh implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Collections.singletonMap("app.commit_status.vulnerability_threshold", "high");
        }
    }

    public static class RequestChangesDisabled implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                "app.commit_status.vulnerability_threshold", "high",
                "app.check_run_write.enabled", "false",
                "app.pull_requests.request_changes.enabled", "false"
            );
        }
    }

    public static class CheckRunWriteDisabled implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                "app.commit_status.vulnerability_threshold", "high",
                "app.check_run_write.enabled", "false"
            );
        }
    }

    public static class BranchAnalysisEnabled implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                "app.branches.analyze.pattern", "release/.*",
                "app.pull_requests.upload_to_dtrack.enabled", "true"
            );
        }
    }

    public static class ArchiveProjectsDisabled implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Collections.singletonMap("app.archive_projects.enabled", "false");
        }
    }
}
