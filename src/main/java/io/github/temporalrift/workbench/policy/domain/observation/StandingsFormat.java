package io.github.temporalrift.workbench.policy.domain.observation;

/** How a game ranks its players, as {@code game.rules.standings.format} announces it. */
public enum StandingsFormat {

    /** The highest total score leads. */
    TOTAL,

    /** Each era awards match points by placement; the most match points lead. */
    ERA_PLACEMENT;

    /** The rules key that names the format. */
    public static final String KEY = "game.rules.standings.format";
}
