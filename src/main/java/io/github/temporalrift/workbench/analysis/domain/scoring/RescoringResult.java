package io.github.temporalrift.workbench.analysis.domain.scoring;

import java.util.List;

import io.github.temporalrift.workbench.shared.game.Faction;

/**
 * The ratios of a run's judged cases under an engine and, per player count, how many cases were judged or truncated.
 */
public record RescoringResult(
        boolean complete, List<Cell> cells, List<Counts> playerCounts, List<Sensitivity> sensitivity) {

    public RescoringResult(boolean complete, List<Cell> cells, List<Counts> playerCounts) {
        this(complete, cells, playerCounts, null);
    }

    public RescoringResult {
        cells = List.copyOf(cells);
        playerCounts = List.copyOf(playerCounts);
        sensitivity = sensitivity == null ? null : List.copyOf(sensitivity);
    }

    /** A 95% percentile interval over resampled seed blocks. */
    public record Interval(double lower, double upper) {}

    /**
     * A faction's win ratio at one player count, with its 95% interval.
     *
     * @param bootstrapped whether block-bootstrap intervals were requested, so {@code interval} is reported even when
     *     {@code null}
     * @param interval the percentile interval, or {@code null} with fewer than two supporting seeds
     * @param control the highest-total results on the same cases, or {@code null} for a highest-total race
     * @param difference the paired difference, or {@code null} for a highest-total race
     */
    public record Cell(
            int playerCount,
            Faction faction,
            double ratio,
            double lower,
            double upper,
            boolean bootstrapped,
            Interval interval,
            Control control,
            Difference difference) {

        public Cell(int playerCount, Faction faction, double ratio, double lower, double upper) {
            this(playerCount, faction, ratio, lower, upper, false, null, null, null);
        }
    }

    /** The highest-total ratio of a placement cell; its bounds are computed like the cell's own. */
    public record Control(double ratio, double lower, double upper, Interval interval) {}

    /** Placement ratio minus control ratio on the same cases. */
    public record Difference(double value, Interval interval) {}

    /**
     * @param meanEras the mean era the races ended in over the judged cases, or {@code null} without any
     * @param winnerChangedCases judged cases whose placement winners differ from the control's, or {@code null} for a
     *     highest-total race
     * @param sharedWinCases judged cases with more than one placement winner, or {@code null}
     * @param fractionalWinCases judged cases whose highest match points are fractional, or {@code null}
     */
    public record Counts(
            int playerCount,
            int judgedCases,
            int truncatedCases,
            Double meanEras,
            Integer winnerChangedCases,
            Integer sharedWinCases,
            Integer fractionalWinCases) {

        public Counts(int playerCount, int judgedCases, int truncatedCases, Double meanEras) {
            this(playerCount, judgedCases, truncatedCases, meanEras, null, null, null);
        }
    }

    public enum Status {
        EVALUATED,
        OUT_OF_RANGE
    }

    public record Sensitivity(String parameter, int direction, Status status, List<SensitivityCell> cells) {
        public Sensitivity {
            cells = List.copyOf(cells);
        }
    }

    public record SensitivityCell(int playerCount, Faction faction, double ratio, double delta) {}
}
