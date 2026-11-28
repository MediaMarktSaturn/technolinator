package com.mediamarktsaturn.technolinator.git;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BranchAnalysisConfigTest {

    @Test
    void disabledByDefault() {
        var cut = new BranchAnalysisConfig(" ", false, false);

        assertThat(cut.enabled()).isFalse();
        assertThat(cut.matches("release/1.0")).isFalse();
        assertThat(BranchAnalysisConfig.DISABLED.enabled()).isFalse();
    }

    @Test
    void enabledByEitherSetting() {
        assertThat(new BranchAnalysisConfig("develop", false, false).enabled()).isTrue();
        assertThat(new BranchAnalysisConfig("", true, false).enabled()).isTrue();
    }

    @Test
    void matchesTheWholeBranchName() {
        var cut = new BranchAnalysisConfig(" release/.*|develop ", false, false);

        assertThat(cut.matches("release/1.0")).isTrue();
        assertThat(cut.matches("develop")).isTrue();
        assertThat(cut.matches("develop-2")).isFalse();
        assertThat(cut.matches("feature/release/1.0")).isFalse();
    }

    @Test
    void invalidPatternFailsEarly() {
        assertThatThrownBy(() -> new BranchAnalysisConfig("release/(", false, false))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("app.branches.analyze.pattern");
    }

    @Test
    void versionsNamedByCommitCantBeCombined() {
        assertThatThrownBy(() -> new BranchAnalysisConfig("develop", false, true)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new BranchAnalysisConfig("", true, true)).isInstanceOf(IllegalStateException.class);
        assertThat(new BranchAnalysisConfig("", false, true).enabled()).isFalse();
    }
}
