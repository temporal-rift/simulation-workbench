package io.github.temporalrift.workbench.execution.domain.run;

import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.game.MatchPoints;

/**
 * A seat's authoritative final score: its total and, when the game was placed by era, its cumulative match points;
 * null under total standings.
 */
public record FinalScore(int seatIndex, Faction faction, int score, MatchPoints matchPoints) {

    /** A final score under total standings, without match points. */
    public FinalScore(int seatIndex, Faction faction, int score) {
        this(seatIndex, faction, score, null);
    }
}
