package io.github.temporalrift.workbench.policy.domain.observation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.shared.game.MatchPoints;

class BoardScoresTest {

    @Test
    void underEraPlacementTheSeatWithMoreMatchPointsLeadsEvenWithTheLowerTotal() {
        var first = new Board.Scores(12, List.of(9), new MatchPoints(2, 1), List.of(new MatchPoints(5, 2)));
        var second = new Board.Scores(9, List.of(12), new MatchPoints(5, 2), List.of(new MatchPoints(2, 1)));

        assertThat(first.leads(false)).isFalse();
        assertThat(second.leads(false)).isTrue();
        assertThat(first.leads(true)).isTrue();
        assertThat(second.leads(true)).isFalse();
    }

    @Test
    void scoresWithoutMatchPointsLeadByTotalWhateverIsAsked() {
        var scores = new Board.Scores(12, List.of(9));

        assertThat(scores.leads(false)).isTrue();
        assertThat(scores.leads(true)).isTrue();
        assertThat(scores.leads()).isTrue();
    }

    @Test
    void equalMatchPointsStillLead() {
        var scores = new Board.Scores(3, List.of(9), new MatchPoints(3, 2), List.of(new MatchPoints(6, 4)));

        assertThat(scores.leads(false)).isTrue();
    }

    @Test
    void matchPointsAreKnownForEverySeatOrForNone() {
        var known = List.of(MatchPoints.ZERO);
        var oneOpponent = List.of(2);
        var twoOpponents = List.of(2, 3);
        assertThatThrownBy(() -> new Board.Scores(1, oneOpponent, MatchPoints.ZERO, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Board.Scores(1, twoOpponents, MatchPoints.ZERO, known))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
