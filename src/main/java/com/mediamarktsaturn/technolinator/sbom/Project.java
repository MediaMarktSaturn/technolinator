package com.mediamarktsaturn.technolinator.sbom;

import java.util.Optional;

/**
 * Representation of a Dependency-Track project
 */
public sealed interface Project {

    /**
     * Several projects, uploaded for the modules of a repository
     *
     * @param url        the parent project grouping them in Dependency-Track, or the search for the projects of the repository if there is none
     * @param projectIds ids of the uploaded projects, without the parent grouping them
     */
    record List(String url, java.util.List<String> projectIds) implements Project {
        public List {
            projectIds = java.util.List.copyOf(projectIds);
        }
    }

    record Available(String url, String projectId, Optional<String> commitSha) implements Project {
    }

    record None() implements Project {
    }

    static Project list(String url, java.util.List<String> projectIds) {
        return new List(url, projectIds);
    }

    static Project available(String url, String projectId, Optional<String> commitSha) {
        return new Available(url, projectId, commitSha);
    }

    static Project none() {
        return new None();
    }
}
