package com.mediamarktsaturn.technolinator.housekeeping;

import com.mediamarktsaturn.technolinator.git.TechnolinatorConfig;
import com.mediamarktsaturn.technolinator.sbom.ConfiguredProjects;
import com.mediamarktsaturn.technolinator.sbom.DependencyTrackProject;
import com.mediamarktsaturn.technolinator.sbom.RepositoryProjectMatcher;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Decides which Dependency-Track projects of a {@link HousekeepingUnit} are to be archived or reactivated, which is one decision made from
 * everything known about the unit, instead of several ones made independently: so the rules can't work against each other (e.g. reactivating a
 * child below a parent that's archived at the same time), and the repository's configuration is read once at most.
 * <p>
 * Rules, each switched on separately:
 * <ul>
 *     <li><b>archive orphaned projects</b>: all active projects of a repository that is archived or doesn't exist anymore</li>
 *     <li><b>archive removed modules</b>: the active child projects of an active repository, whose module isn't described by the repository's
 *     configuration anymore, see {@link ConfiguredModules}. A project with active descendants that aren't obsolete themselves is kept,
 *     as Dependency-Track rejects archiving it</li>
 *     <li><b>archive deleted branches</b>: the active projects of an active repository, that are versions named like branches of it (analyzed on push,
 *     or as pull-request, see {@code BranchAnalysisConfig}), which don't exist anymore. The versions of the default branch are never touched</li>
 *     <li><b>reactivate projects</b>: archived projects of an active repository, of which no version is active. Of several archived versions,
 *     the one with the latest BOM import, none if that can't be told. Children of removed modules (if that rule is on) and children whose parent
 *     stays archived, or gets archived, stay archived. If the rule for deleted branches is on, only versions of the default branch are reactivated,
 *     as the latest import might as well be the one of a deleted branch</li>
 * </ul>
 * Only projects definitely belonging to an active repository ({@link RepositoryProjectMatcher#select}) are touched by the latter two.
 * This is pure planning on the snapshot of the run, the {@link ProjectStateChanger} verifies it against the current state before changing anything.
 */
final class ProjectStatePlanner {

    private ProjectStatePlanner() {
    }

    /**
     * Why the state of a project is changed
     */
    enum Reason {
        REPOSITORY_ARCHIVED(true, "the repository is archived"),
        REPOSITORY_GONE(true, "the repository doesn't exist anymore"),
        MODULE_REMOVED(true, "their module isn't part of the repository's configuration anymore"),
        BRANCH_DELETED(true, "their branch doesn't exist anymore"),
        SUPERSEDED(true, "they can't be renamed, as the new name is taken already"),
        REPOSITORY_ACTIVE(false, "they belong to the active repository");

        final boolean archive;
        final String description;

        Reason(boolean archive, String description) {
            this.archive = archive;
            this.description = description;
        }

        /**
         * @return the value for the structured log
         */
        String logValue() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * A project to archive or to reactivate
     */
    record Change(DependencyTrackProject project, Reason reason) {

        boolean archive() {
            return reason.archive;
        }
    }

    /**
     * The switches of the rules
     */
    record Rules(boolean archiveOrphaned, boolean archiveRemovedModules, boolean reactivate, boolean archiveDeletedBranches) {

        Rules(boolean archiveOrphaned, boolean archiveRemovedModules, boolean reactivate) {
            this(archiveOrphaned, archiveRemovedModules, reactivate, false);
        }

        boolean any() {
            return archiveOrphaned || archiveRemovedModules || reactivate || archiveDeletedBranches;
        }
    }

    /**
     * The names of the projects a repository's configuration describes, as the analysis of the default branch names them
     * (see {@link ConfiguredProjects}), and whether the configuration enables the analysis.
     * Without configuration, the repository itself is the only project.
     */
    record ConfiguredModules(Set<String> names, boolean enabled) {

        static ConfiguredModules of(String repositoryName, Optional<TechnolinatorConfig> config) {
            return new ConfiguredModules(
                ConfiguredProjects.projectNames(repositoryName, config),
                config.map(TechnolinatorConfig::enable).orElse(true)
            );
        }

        boolean describes(DependencyTrackProject project) {
            return names.stream().anyMatch(name -> name.equalsIgnoreCase(project.name()));
        }
    }

    /**
     * Cheap check on the snapshot, whether {@link #plan} might change anything for the unit at all
     */
    static boolean mightApply(HousekeepingUnit unit, Rules rules) {
        return switch (unit.repositoryState()) {
            case ARCHIVED, GONE -> rules.archiveOrphaned() && !unit.activeProjects().isEmpty();
            case ACTIVE -> (rules.archiveRemovedModules() && unit.activeProjects().stream().anyMatch(ProjectStatePlanner::isChild))
                || (rules.reactivate() && unit.projects().stream().anyMatch(project -> !project.active()))
                || needsBranches(unit, rules);
            default -> false;
        };
    }

    /**
     * @return whether {@link #plan} needs to know which of the branch versions of the unit's projects are gone, which costs requests to GitHub
     */
    static boolean needsBranches(HousekeepingUnit unit, Rules rules) {
        return rules.archiveDeletedBranches() && unit.repositoryState() == GitHubRepositoryIndex.State.ACTIVE && !branchVersions(unit).isEmpty();
    }

    /**
     * @return the versions of the active projects belonging to the unit's repository, that are not the default branch, in order of appearance.
     * Empty if the default branch is not known.
     */
    static Set<String> branchVersions(HousekeepingUnit unit) {
        var defaultBranch = defaultBranch(unit);
        if (defaultBranch.isEmpty()) {
            return Set.of();
        }
        return belonging(unit).stream()
            .filter(DependencyTrackProject::active)
            .map(DependencyTrackProject::version)
            .filter(version -> version != null && !version.isBlank() && !version.equals(defaultBranch.get()))
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static Optional<String> defaultBranch(HousekeepingUnit unit) {
        return unit.repository().map(GitHubRepo::defaultBranch).filter(branch -> !branch.isBlank());
    }

    /**
     * @return whether {@link #plan} needs to know the configuration of the unit's repository, which costs requests to GitHub
     */
    static boolean needsConfiguration(HousekeepingUnit unit, Rules rules) {
        if (!rules.archiveRemovedModules() || unit.repositoryState() != GitHubRepositoryIndex.State.ACTIVE) {
            return false;
        }
        var belonging = belonging(unit);
        if (belonging.stream().anyMatch(project -> project.active() && isChild(project))) {
            return true;
        }
        // archived children of removed modules must not be reactivated
        return rules.reactivate() && reactivations(unit, belonging, Set.of(), project -> true, project -> false).stream().anyMatch(ProjectStatePlanner::isChild);
    }

    /**
     * @param modules         The configuration of the unit's repository, required if {@link #needsConfiguration} tells so
     * @param missingBranches The branch versions found to be gone, see {@link #branchVersions}, only looked at if the rule for deleted branches is on
     * @return the changes to make, archiving ones first
     */
    static List<Change> plan(HousekeepingUnit unit, Rules rules, Optional<ConfiguredModules> modules, Set<String> missingBranches) {
        return switch (unit.repositoryState()) {
            case ARCHIVED -> rules.archiveOrphaned() ? archiveAll(unit, Reason.REPOSITORY_ARCHIVED) : List.of();
            case GONE -> rules.archiveOrphaned() ? archiveAll(unit, Reason.REPOSITORY_GONE) : List.of();
            case ACTIVE -> planForActiveRepository(unit, rules, modules, missingBranches);
            default -> List.of();
        };
    }

    /**
     * @param modules The configuration of the unit's repository, required if {@link #needsConfiguration} tells so
     * @return the changes to make, archiving ones first
     */
    static List<Change> plan(HousekeepingUnit unit, Rules rules, Optional<ConfiguredModules> modules) {
        return plan(unit, rules, modules, Set.of());
    }

    private static List<Change> archiveAll(HousekeepingUnit unit, Reason reason) {
        return unit.activeProjects().stream().map(project -> new Change(project, reason)).toList();
    }

    private static List<Change> planForActiveRepository(HousekeepingUnit unit, Rules rules, Optional<ConfiguredModules> modules, Set<String> missingBranches) {
        if (modules.isEmpty() && needsConfiguration(unit, rules)) {
            throw new IllegalArgumentException("The configuration of the repository is required to plan " + unit.subject());
        }
        var belonging = belonging(unit);
        var changes = new ArrayList<Change>();

        if (rules.archiveRemovedModules() && modules.filter(ConfiguredModules::enabled).isPresent()) {
            obsoleteModules(unit, belonging, modules.get()).forEach(project -> changes.add(new Change(project, Reason.MODULE_REMOVED)));
        }

        if (rules.archiveDeletedBranches()) {
            var defaultBranch = defaultBranch(unit);
            var planned = changes.stream().map(change -> change.project().uuid()).collect(Collectors.toSet());
            belonging.stream()
                .filter(DependencyTrackProject::active)
                .filter(project -> project.version() != null && defaultBranch.isPresent() && !defaultBranch.get().equals(project.version()))
                .filter(project -> missingBranches.contains(project.version()))
                .filter(project -> !planned.contains(project.uuid()))
                .forEach(project -> changes.add(new Change(project, Reason.BRANCH_DELETED)));
        }

        if (rules.reactivate()) {
            var archiving = changes.stream().map(change -> change.project().uuid()).collect(Collectors.toSet());
            // modules removed from git stay archived, regardless of whether the configuration enables the analysis
            Predicate<DependencyTrackProject> excluded = rules.archiveRemovedModules() && modules.isPresent()
                ? project -> isChild(project) && !modules.get().describes(project)
                : project -> false;
            Predicate<DependencyTrackProject> eligible = project -> true;
            if (rules.archiveDeletedBranches()) {
                // the default branch is the one to be active, the latest import might be the one of a branch
                var defaultBranch = defaultBranch(unit);
                eligible = project -> defaultBranch.isEmpty() || defaultBranch.get().equals(project.version());
            }
            reactivations(unit, belonging, archiving, eligible, excluded).forEach(project -> changes.add(new Change(project, Reason.REPOSITORY_ACTIVE)));
        }
        return List.copyOf(changes);
    }

    /**
     * @return the active children belonging to the repository, that aren't described by its configuration and can be archived
     */
    private static List<DependencyTrackProject> obsoleteModules(HousekeepingUnit unit, List<DependencyTrackProject> belonging, ConfiguredModules modules) {
        var obsolete = new LinkedHashMap<String, DependencyTrackProject>();
        belonging.stream()
            .filter(DependencyTrackProject::active)
            .filter(ProjectStatePlanner::isChild)
            .filter(project -> !modules.describes(project))
            .forEach(project -> obsolete.put(project.uuid(), project));

        // a parent can't be archived with active children, that are no obsolete modules themselves, which cascades up the hierarchy
        var active = unit.activeProjects();
        boolean removed;
        do {
            removed = obsolete.values().removeIf(candidate -> active.stream()
                .anyMatch(project -> project.parentUuid().filter(candidate.uuid()::equals).isPresent() && !obsolete.containsKey(project.uuid())));
        } while (removed);
        return List.copyOf(obsolete.values());
    }

    /**
     * @param archiving uuids of the projects that get archived
     * @param eligible  versions that are considered for being reactivated, the others are left alone
     * @param excluded  projects that must stay archived
     */
    private static List<DependencyTrackProject> reactivations(HousekeepingUnit unit, List<DependencyTrackProject> belonging, Set<String> archiving,
                                                              Predicate<DependencyTrackProject> eligible, Predicate<DependencyTrackProject> excluded) {
        var byName = new LinkedHashMap<String, List<DependencyTrackProject>>();
        belonging.forEach(project -> byName.computeIfAbsent(project.name(), name -> new ArrayList<>()).add(project));

        var candidates = new LinkedHashMap<String, DependencyTrackProject>();
        for (var allVersions : byName.values()) {
            if (allVersions.stream().anyMatch(DependencyTrackProject::active)) {
                // the upload archives the other versions of a project, so archived versions next to an active one are expected
                continue;
            }
            var versions = allVersions.stream().filter(eligible).toList();
            if (versions.size() == 1) {
                candidates.put(versions.getFirst().uuid(), versions.getFirst());
            } else {
                versions.stream()
                    .filter(version -> version.lastBomImport().isPresent())
                    .max(Comparator.comparing(version -> version.lastBomImport().orElseThrow()))
                    .ifPresent(latest -> candidates.put(latest.uuid(), latest));
            }
        }
        candidates.values().removeIf(excluded);

        // children are better left archived than active below a parent staying archived, which cascades down the hierarchy
        var archived = unit.projects().stream().filter(project -> !project.active()).map(DependencyTrackProject::uuid).collect(Collectors.toSet());
        boolean removed;
        do {
            removed = candidates.values().removeIf(candidate -> candidate.parentUuid()
                .filter(parent -> archiving.contains(parent) || (archived.contains(parent) && !candidates.containsKey(parent)))
                .isPresent());
        } while (removed);
        return List.copyOf(candidates.values());
    }

    /**
     * @return the projects definitely belonging to the unit's repository, see {@link RepositoryProjectMatcher#select}
     */
    private static List<DependencyTrackProject> belonging(HousekeepingUnit unit) {
        return unit.repository()
            .map(repository -> RepositoryProjectMatcher.select(unit.projects(), repository.name(), repository.gitUrl(), repository.htmlUrl()))
            .orElse(List.of());
    }

    private static boolean isChild(DependencyTrackProject project) {
        return project.parentUuid().isPresent();
    }
}
