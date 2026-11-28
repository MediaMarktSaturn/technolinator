package com.mediamarktsaturn.technolinator.events;

import com.mediamarktsaturn.technolinator.git.TechnolinatorConfig;
import org.kohsuke.github.GHEventPayload;
import org.kohsuke.github.GHRepository;

import java.net.URL;
import java.util.Optional;

/**
 * Data type used to transport pull-request event notifications along the process
 */
public record PullRequestEvent(
    GHEventPayload.PullRequest payload,
    Optional<TechnolinatorConfig> config
) implements Event {

    @Override
    public String branch() {
        return payload.getPullRequest().getHead().getRef();
    }

    /**
     * @return the branch the pull-request is to be merged into
     */
    public String baseBranch() {
        return payload.getPullRequest().getBase().getRef();
    }

    @Override
    public String ref() {
        return "refs/heads/" + branch();
    }

    @Override
    public URL repoUrl() {
        return payload.getRepository().getHtmlUrl();
    }

    @Override
    public String defaultBranch() {
        return payload.getRepository().getDefaultBranch();
    }

    @Override
    public GHRepository repository() {
        return payload.getRepository();
    }

    @Override
    public String version() {return payload.getPullRequest().getHead().getSha();}

    @Override
    public boolean fromFork() {
        try {
            var head = payload.getPullRequest().getHead().getRepository();
            return head == null || !payload.getRepository().getFullName().equalsIgnoreCase(head.getFullName());
        } catch (RuntimeException e) {
            // unknown origin is treated like an untrusted one
            return true;
        }
    }
}
