package io.github.temporalrift.workbench.execution.domain.run;

import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.game.MatchPoints;

/** One seat's terminal evidence uses either objective marks or historical point standings. */
public record FinalScore(
        int seatIndex, Faction faction, Integer score, MatchPoints matchPoints, Integer objectiveMarks) {

    public FinalScore {
        if ((score == null) == (objectiveMarks == null) || (objectiveMarks != null && matchPoints != null)) {
            throw new IllegalArgumentException("Expected either historical standings or objective marks");
        }
    }

    public static FinalScore banked(int seatIndex, Faction faction, int total) {
        return new FinalScore(seatIndex, faction, null, null, total);
    }

    public FinalScore(int seatIndex, Faction faction, int score, MatchPoints matchPoints) {
        this(seatIndex, faction, score, matchPoints, null);
    }

    /** A final score under total standings, without match points. */
    public FinalScore(int seatIndex, Faction faction, int score) {
        this(seatIndex, faction, score, null);
    }
}
