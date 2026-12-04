package io.github.temporalrift.workbench.shared.game;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class MatchPointsTest {

    @Test
    void aFractionIsKeptInLowestTermsSoEqualValuesAreEqual() {
        assertThat(new MatchPoints(10, 4)).isEqualTo(new MatchPoints(5, 2));
        assertThat(new MatchPoints(0, 7)).isEqualTo(MatchPoints.ZERO);
        assertThat(new MatchPoints(6, 3)).hasToString("2");
        assertThat(new MatchPoints(5, 2)).hasToString("5/2");
    }

    @Test
    void valuesCompareExactlyWithoutRounding() {
        assertThat(new MatchPoints(5, 2)).isGreaterThan(new MatchPoints(2, 1));
        assertThat(new MatchPoints(1, 3)).isLessThan(new MatchPoints(334, 1000));
        assertThat(new MatchPoints(2, 4)).isEqualByComparingTo(new MatchPoints(1, 2));
    }

    @Test
    void aNegativeValueOrAMissingDenominatorIsRefused() {
        assertThatThrownBy(() -> new MatchPoints(-1, 2)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MatchPoints(1, 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
