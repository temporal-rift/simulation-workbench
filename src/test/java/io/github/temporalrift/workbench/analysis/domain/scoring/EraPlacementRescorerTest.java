package io.github.temporalrift.workbench.analysis.domain.scoring;

import static io.github.temporalrift.workbench.analysis.domain.scoring.BetOutcome.NOT_PLACED;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.shared.game.EndReason;
import io.github.temporalrift.workbench.shared.game.Faction;

/** The acceptance examples of the era-placement re-scoring contract, each on its own recorded game. */
class EraPlacementRescorerTest {

    private static final int UNITS = Rescorer.SHARE_UNITS;
    private static final Standings PLACEMENT = new Standings(Standings.Format.ERA_PLACEMENT, List.of(2, 1));

    private static ScoringEngine engine(
            int maxEras, Standings standings, List<ExclusiveGroup> groups, Integer floor, ReasonPoints... points) {
        return new ScoringEngine(maxEras, List.of(points), List.of(), standings, groups, floor);
    }

    /** One era each of the given seats' reasons. */
    private static RecordedGame game(List<List<List<String>>> reasonsBySeatAndEra) {
        var eras = reasonsBySeatAndEra.getFirst().size();
        var seats = new ArrayList<List<RecordedGame.Era>>();
        var factions = new ArrayList<Faction>();
        for (var seat = 0; seat < reasonsBySeatAndEra.size(); seat++) {
            factions.add(Faction.values()[seat]);
            seats.add(reasonsBySeatAndEra.get(seat).stream()
                    .map(reasons -> new RecordedGame.Era(NOT_PLACED, reasons))
                    .toList());
        }
        return new RecordedGame(factions.size(), "1", factions, EndReason.TIMELINE_STABILIZED, eras, seats);
    }

    private static Rescorer.Verdict.Judged judge(ScoringEngine engine, RecordedGame game) {
        return (Rescorer.Verdict.Judged) new Rescorer(engine).judge(game, game.eras());
    }

    @Test
    void aThreeWayTieForFirstGivesExactlyOnePointEach() {
        var engine = engine(1, PLACEMENT, List.of(), null, new ReasonPoints("FIVE", 5));
        var game = game(List.of(List.of(List.of("FIVE")), List.of(List.of("FIVE")), List.of(List.of("FIVE"))));

        var verdict = judge(engine, game);

        assertThat(verdict.placement().matchUnits()).containsExactly((long) UNITS, (long) UNITS, (long) UNITS);
        assertThat(verdict.shares()).containsExactly(20, 20, 20);
    }

    @Test
    void scoresSixThreeThreeZeroGiveTwoHalfHalfZero() {
        var engine = engine(
                1,
                PLACEMENT,
                List.of(),
                null,
                new ReasonPoints("SIX", 6),
                new ReasonPoints("THREE", 3),
                new ReasonPoints("ZERO", 0));
        var game = game(List.of(
                List.of(List.of("SIX")),
                List.of(List.of("THREE")),
                List.of(List.of("THREE")),
                List.of(List.of("ZERO"))));

        var verdict = judge(engine, game);

        assertThat(verdict.placement().matchUnits()).containsExactly(2L * UNITS, UNITS / 2L, UNITS / 2L, 0L);
        assertThat(verdict.shares()).containsExactly(UNITS, 0, 0, 0);
    }

    @Test
    void anEraWithoutAPositiveScoreAwardsNothing() {
        var engine = engine(1, PLACEMENT, List.of(), null, new ReasonPoints("ZERO", 0), new ReasonPoints("LOSS", -2));
        var game = game(List.of(List.of(List.of("ZERO")), List.of(List.of("LOSS")), List.of(List.of())));

        var verdict = judge(engine, game);

        assertThat(verdict.placement().matchUnits()).containsExactly(0L, 0L, 0L);
        assertThat(verdict.shares()).containsExactly(20, 20, 20);
    }

    @Test
    void aSplitCumulativeWinSharesTheWinWhileTheControlPicksADifferentWinner() {
        var engine = engine(
                2,
                PLACEMENT,
                List.of(),
                null,
                new ReasonPoints("THREE", 3),
                new ReasonPoints("FIVE", 5),
                new ReasonPoints("SIX", 6));
        // Era 1 ranks seat 0 over seat 1, era 2 ranks seat 1 over seat 0: both reach 3 match points, while the
        // highest total (8 against 9) belongs to seat 1.
        var game = game(List.of(
                List.of(List.of("FIVE"), List.of("THREE")),
                List.of(List.of("THREE"), List.of("SIX")),
                List.of(List.of(), List.of())));

        var verdict = judge(engine, game);

        assertThat(verdict.placement().matchUnits()).containsExactly(3L * UNITS, 3L * UNITS, 0L);
        assertThat(verdict.shares()).containsExactly(UNITS / 2, UNITS / 2, 0);
        assertThat(verdict.placement().controlShares()).containsExactly(0, UNITS, 0);
        assertThat(verdict.placement().fractional()).isFalse();
    }

    @Test
    void aSharedFirstPlaceMakesTheMatchPointsFractional() {
        var engine = engine(1, PLACEMENT, List.of(), null, new ReasonPoints("FIVE", 5), new ReasonPoints("ONE", 1));
        var game = game(List.of(List.of(List.of("FIVE")), List.of(List.of("FIVE")), List.of(List.of("ONE"))));

        var verdict = judge(engine, game);

        // The two seats share first and second place: (2 + 1) / 2 = 1.5 each, and the third seat is unplaced.
        assertThat(verdict.placement().matchUnits()).containsExactly(UNITS * 3L / 2, UNITS * 3L / 2, 0L);
        assertThat(verdict.placement().fractional()).isTrue();
    }

    @Test
    void anExclusiveGroupCreditsOnlyItsFirstListedReasonOnce() {
        var eraser = new ExclusiveGroup(
                "eraser", List.of("ANNIHILATED_OUTCOME", "CORRUPTED_OPPONENT_CARD", "ANNIHILATION_WASTED"));
        var engine = engine(
                1,
                PLACEMENT,
                List.of(eraser),
                null,
                new ReasonPoints("ANNIHILATED_OUTCOME", 3),
                new ReasonPoints("CORRUPTED_OPPONENT_CARD", 2),
                new ReasonPoints("ANNIHILATION_WASTED", -1),
                new ReasonPoints("FIVE", 5));
        // One Annihilate and two Corrupts credit one ANNIHILATED_OUTCOME and zero Corrupts: 3, below the 5 of the
        // fourth seat. Ungrouped, the first seat would score 3 + 2 + 2 = 7.
        var game = game(List.of(
                List.of(List.of("ANNIHILATED_OUTCOME", "CORRUPTED_OPPONENT_CARD", "CORRUPTED_OPPONENT_CARD")),
                List.of(List.of("CORRUPTED_OPPONENT_CARD", "CORRUPTED_OPPONENT_CARD", "ANNIHILATION_WASTED")),
                List.of(List.of()),
                List.of(List.of("FIVE"))));

        var verdict = judge(engine, game);

        // Seat 3 (5) first, seat 0 (3) second, seat 1 (one Corrupt, 2) third and unplaced.
        assertThat(verdict.placement().matchUnits()).containsExactly((long) UNITS, 0L, 0L, 2L * UNITS);
        assertThat(verdict.placement().controlShares()).containsExactly(0, 0, 0, UNITS);
    }

    @Test
    void theMinimumEraScoreRaisesAPricedEraBeforeRankingAndBeforeTheTotals() {
        var loss = new ReasonPoints("LOSS", -3);
        var gain = new ReasonPoints("GAIN", 2);
        var small = new ReasonPoints("SMALL", 1);
        var floored = engine(2, Standings.TOTAL, List.of(), 0, loss, gain, small);
        var unfloored = engine(2, Standings.TOTAL, List.of(), null, loss, gain, small);
        // Seat 0: -3 then 2; seat 1: 0 then 1.
        var game = game(List.of(List.of(List.of("LOSS"), List.of("GAIN")), List.of(List.of(), List.of("SMALL"))));

        assertThat(judge(floored, game).shares()).containsExactly(UNITS, 0);
        assertThat(judge(unfloored, game).shares()).containsExactly(0, UNITS);
    }

    @Test
    void aTotalRaceKeepsItsSharesWithoutAPlacementReport() {
        var engine = engine(1, Standings.TOTAL, List.of(), null, new ReasonPoints("FIVE", 5));
        var game = game(List.of(List.of(List.of("FIVE")), List.of(List.of("FIVE"))));

        var verdict = judge(engine, game);

        assertThat(verdict.placement()).isNull();
        assertThat(verdict.shares()).containsExactly(UNITS / 2, UNITS / 2);
    }

    @Test
    void awardsNearTheIntegerLimitDoNotOverflowTheSharedPlaces() {
        var huge = new Standings(Standings.Format.ERA_PLACEMENT, List.of(Integer.MAX_VALUE, Integer.MAX_VALUE));
        var engine = engine(1, huge, List.of(), null, new ReasonPoints("FIVE", 5), new ReasonPoints("ZERO", 0));
        var game = game(List.of(List.of(List.of("FIVE")), List.of(List.of("FIVE")), List.of(List.of("ZERO"))));

        var verdict = judge(engine, game);

        assertThat(verdict.placement().matchUnits().get(0)).isPositive();
        assertThat(verdict.placement().matchUnits().get(2)).isZero();
        assertThat(verdict.shares()).containsExactly(UNITS / 2, UNITS / 2, 0);
    }
}
