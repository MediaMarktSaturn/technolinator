package com.mediamarktsaturn.technolinator.housekeeping;

import com.mediamarktsaturn.technolinator.housekeeping.ProjectStatePlanner.Change;
import com.mediamarktsaturn.technolinator.housekeeping.ProjectStatePlanner.ConfiguredModules;
import com.mediamarktsaturn.technolinator.housekeeping.ProjectStatePlanner.Reason;
import com.mediamarktsaturn.technolinator.housekeeping.ProjectStatePlanner.Rules;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static com.mediamarktsaturn.technolinator.housekeeping.GitHubRepositoryIndex.State.GONE;
import static com.mediamarktsaturn.technolinator.housekeeping.GitHubRepositoryIndex.State.UNKNOWN;
import static com.mediamarktsaturn.technolinator.housekeeping.HousekeepingTestData.child;
import static com.mediamarktsaturn.technolinator.housekeeping.HousekeepingTestData.inactive;
import static com.mediamarktsaturn.technolinator.housekeeping.HousekeepingTestData.project;
import static com.mediamarktsaturn.technolinator.housekeeping.HousekeepingTestData.repo;
import static com.mediamarktsaturn.technolinator.housekeeping.HousekeepingTestData.uploadedAt;
import static com.mediamarktsaturn.technolinator.housekeeping.HousekeepingTestData.withVersion;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProjectStatePlannerTest {

    private static final HousekeepingRun RUN = new HousekeepingRun("run-1", Instant.parse("2026-01-01T02:00:00Z"), false);
    private static final Rules ALL = new Rules(true, true, true);
    private static final ConfiguredModules ONLY_FIRST = new ConfiguredModules(Set.of("app", "app-first"), true);

    private static List<String> plan(HousekeepingUnit unit, Rules rules, Optional<ConfiguredModules> modules) {
        return ProjectStatePlanner.plan(unit, rules, modules).stream()
            .map(change -> change.reason() + ":" + change.project().uuid())
            .toList();
    }

    @Test
    void archivesAllActiveProjectsOfArchivedOrGoneRepositories() {
        var archived = HousekeepingUnit.of(RUN, repo("org", "app", true), List.of(
            project("p", "app", "org", "app"), inactive(project("old", "app", "org", "app"))));
        var gone = HousekeepingUnit.withoutRepository(RUN, List.of(project("g", "gone", "org", "gone")), GONE);

        assertThat(plan(archived, ALL, Optional.empty())).containsExactly("REPOSITORY_ARCHIVED:p");
        assertThat(plan(gone, ALL, Optional.empty())).containsExactly("REPOSITORY_GONE:g");
        assertThat(plan(gone, new Rules(false, true, true), Optional.empty())).isEmpty();
    }

    @Test
    void leavesUnknownUnitsAlone() {
        var unit = HousekeepingUnit.withoutRepository(RUN, List.of(project("p", "app", "org", "app")), UNKNOWN);

        assertThat(ProjectStatePlanner.mightApply(unit, ALL)).isFalse();
        assertThat(plan(unit, ALL, Optional.empty())).isEmpty();
    }

    @Test
    void plansArchivingAndReactivatingTogether() {
        var unit = HousekeepingUnit.of(RUN, repo("org", "app", false), List.of(
            project("parent", "app", "org", "app"),
            child("removed", "app-removed", "parent", "org", "app"),
            inactive(child("first", "app-first", "parent", "org", "app"))));

        assertThat(ProjectStatePlanner.needsConfiguration(unit, ALL)).isTrue();
        assertThat(plan(unit, ALL, Optional.of(ONLY_FIRST))).containsExactly("MODULE_REMOVED:removed", "REPOSITORY_ACTIVE:first");
    }

    @Test
    void doesNotReactivateChildrenOfProjectsBeingArchived() {
        var unit = HousekeepingUnit.of(RUN, repo("org", "app", false), List.of(
            project("parent", "app", "org", "app"),
            child("removed", "app-removed", "parent", "org", "app"),
            inactive(child("first", "app-first", "removed", "org", "app"))));

        assertThat(plan(unit, ALL, Optional.of(ONLY_FIRST))).containsExactly("MODULE_REMOVED:removed");
    }

    @Test
    void keepsRemovedModulesArchived() {
        var unit = HousekeepingUnit.of(RUN, repo("org", "app", false), List.of(
            project("parent", "app", "org", "app"),
            inactive(child("removed", "app-removed", "parent", "org", "app"))));

        assertThat(ProjectStatePlanner.needsConfiguration(unit, ALL)).isTrue();
        assertThat(plan(unit, ALL, Optional.of(ONLY_FIRST))).isEmpty();
        // without the rule for removed modules, children are reactivated as any other project
        assertThat(ProjectStatePlanner.needsConfiguration(unit, new Rules(true, false, true))).isFalse();
        assertThat(plan(unit, new Rules(true, false, true), Optional.empty())).containsExactly("REPOSITORY_ACTIVE:removed");
    }

    @Test
    void keepsRemovedModulesArchivedEvenIfTheAnalysisIsDisabled() {
        var disabled = new ConfiguredModules(Set.of("app", "app-first"), false);
        var unit = HousekeepingUnit.of(RUN, repo("org", "app", false), List.of(
            project("parent", "app", "org", "app"),
            child("active-removed", "app-gone", "parent", "org", "app"),
            inactive(child("removed", "app-removed", "parent", "org", "app")),
            inactive(child("first", "app-first", "parent", "org", "app"))));

        // nothing is archived for a repository disabling the analysis, but removed modules aren't reactivated either
        assertThat(plan(unit, ALL, Optional.of(disabled))).containsExactly("REPOSITORY_ACTIVE:first");
    }

    @Test
    void doesNotNeedConfigurationWithoutChildren() {
        var unit = HousekeepingUnit.of(RUN, repo("org", "app", false), List.of(
            project("p", "app", "org", "app"), inactive(project("old", "app-old", "org", "app"))));

        assertThat(ProjectStatePlanner.needsConfiguration(unit, ALL)).isFalse();
        assertThat(plan(unit, ALL, Optional.empty())).containsExactly("REPOSITORY_ACTIVE:old");
    }

    @Test
    void refusesToPlanWithoutRequiredConfiguration() {
        var unit = HousekeepingUnit.of(RUN, repo("org", "app", false), List.of(
            project("parent", "app", "org", "app"), child("module", "app-api", "parent", "org", "app")));

        assertThatThrownBy(() -> ProjectStatePlanner.plan(unit, ALL, Optional.empty())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void reasonsTellTheChange() {
        assertThat(new Change(project("p", "app", "org", "app"), Reason.REPOSITORY_ACTIVE).archive()).isFalse();
        assertThat(Reason.SUPERSEDED.archive).isTrue();
        assertThat(Reason.MODULE_REMOVED.logValue()).isEqualTo("module_removed");
        assertThat(Reason.BRANCH_DELETED.archive).isTrue();
        assertThat(Reason.BRANCH_DELETED.logValue()).isEqualTo("branch_deleted");
    }

    private static final Rules BRANCHES = new Rules(false, false, false, true);

    private static HousekeepingUnit unitWithBranches() {
        return HousekeepingUnit.of(RUN, repo("org", "app", false, "main"), List.of(
            project("main", "app", "org", "app"),
            withVersion(project("x", "app", "org", "app"), "feature/x"),
            withVersion(project("y", "app", "org", "app"), "feature/y"),
            withVersion(inactive(project("z", "app", "org", "app")), "feature/z")));
    }

    @Test
    void archivesVersionsOfDeletedBranches() {
        var unit = unitWithBranches();

        assertThat(ProjectStatePlanner.mightApply(unit, BRANCHES)).isTrue();
        assertThat(ProjectStatePlanner.needsBranches(unit, BRANCHES)).isTrue();
        // archived versions and the one of the default branch don't need to be looked at
        assertThat(ProjectStatePlanner.branchVersions(unit)).containsExactly("feature/x", "feature/y");
        assertThat(ProjectStatePlanner.plan(unit, BRANCHES, Optional.empty(), Set.of("feature/x", "feature/z")).stream()
            .map(change -> change.reason() + ":" + change.project().uuid()))
            .containsExactly("BRANCH_DELETED:x");
    }

    @Test
    void neverArchivesTheDefaultBranch() {
        var unit = unitWithBranches();

        assertThat(ProjectStatePlanner.plan(unit, BRANCHES, Optional.empty(), Set.of("main"))).isEmpty();
    }

    @Test
    void leavesBranchesAloneIfTheRuleIsOffOrTheDefaultBranchIsUnknown() {
        var unit = unitWithBranches();
        var unknownDefault = HousekeepingUnit.of(RUN, repo("org", "app", false), List.of(
            project("main", "app", "org", "app"), withVersion(project("x", "app", "org", "app"), "feature/x")));

        assertThat(ProjectStatePlanner.needsBranches(unit, ALL)).isFalse();
        assertThat(ProjectStatePlanner.plan(unit, ALL, Optional.empty(), Set.of("feature/x"))).isEmpty();
        assertThat(ProjectStatePlanner.needsBranches(unknownDefault, BRANCHES)).isFalse();
        assertThat(ProjectStatePlanner.plan(unknownDefault, BRANCHES, Optional.empty(), Set.of("feature/x"))).isEmpty();
    }

    @Test
    void doesNotLookAtBranchesOfArchivedRepositories() {
        var archived = HousekeepingUnit.of(RUN, repo("org", "app", true, "main"), List.of(
            project("main", "app", "org", "app"), withVersion(project("x", "app", "org", "app"), "feature/x")));

        assertThat(ProjectStatePlanner.needsBranches(archived, BRANCHES)).isFalse();
        assertThat(ProjectStatePlanner.plan(archived, BRANCHES, Optional.empty(), Set.of("feature/x"))).isEmpty();
    }

    @Test
    void toleratesProjectsWithoutVersion() {
        var unit = HousekeepingUnit.of(RUN, repo("org", "app", false, "main"), List.of(
            project("main", "app", "org", "app"),
            withVersion(project("none", "app-other", "org", "app"), null),
            inactive(withVersion(project("old", "app-old", "org", "app"), null))));

        assertThat(ProjectStatePlanner.branchVersions(unit)).isEmpty();
        assertThat(ProjectStatePlanner.plan(unit, new Rules(false, false, true, true), Optional.empty(), Set.of("feature/x"))).isEmpty();
    }

    @Test
    void reactivatesTheDefaultBranchRatherThanTheLatestImportedVersion() {
        var unit = HousekeepingUnit.of(RUN, repo("org", "app", false, "main"), List.of(
            inactive(project("main", "app", "org", "app")),
            uploadedAt(withVersion(inactive(project("x", "app", "org", "app")), "feature/x"), Instant.parse("2026-01-01T00:00:00Z"))));

        assertThat(plan(unit, new Rules(false, false, true), Optional.empty())).containsExactly("REPOSITORY_ACTIVE:x");
        assertThat(plan(unit, new Rules(false, false, true, true), Optional.empty())).containsExactly("REPOSITORY_ACTIVE:main");
    }
}
