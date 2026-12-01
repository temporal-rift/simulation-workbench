package io.github.temporalrift.workbench.analysis.domain.scoring;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;

import io.github.temporalrift.workbench.analysis.domain.report.BlockTallies;
import io.github.temporalrift.workbench.analysis.domain.statistics.BlockBootstrap;
import io.github.temporalrift.workbench.analysis.domain.statistics.BlockSeries;
import io.github.temporalrift.workbench.analysis.domain.statistics.ResampledBlocks;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.random.SplitMix64;

/**
 * Turns the verdicts of a run's cases into win ratios per player count and faction. The independent block of the
 * interval is the seed, as in the run report.
 */
public final class RescoringCalculator {

    private static final String STREAM = "rescoring";
    private static final String REQUESTED_STREAM = "rescoring-block-bootstrap";

    private RescoringCalculator() {}

    /** One succeeded case and what the engine's race made of it. */
    public record Judgement(int playerCount, String seed, List<Faction> factions, Rescorer.Verdict verdict) {}

    public record Ratio(int playerCount, Faction faction, double ratio) {}

    /**
     * Block-bootstrap intervals of a request.
     *
     * @param seed the request's fixed seed for resampling seed blocks
     */
    public record Bootstrap(long seed, int resamples) {}

    /** @param resamplingKey what the intervals' resampling derives from, so equal requests give equal intervals */
    public static RescoringResult calculate(boolean complete, String resamplingKey, List<Judgement> judgements) {
        return calculate(complete, resamplingKey, judgements, null);
    }

    /** @param bootstrap the requested block-bootstrap intervals, or {@code null} for none */
    public static RescoringResult calculate(
            boolean complete, String resamplingKey, List<Judgement> judgements, Bootstrap bootstrap) {
        return calculate(complete, resamplingKey, judgements, true, bootstrap, false);
    }

    /** @param placement whether the race is era placement, whose diagnostics are counts even when no case is judged */
    public static RescoringResult calculate(
            boolean complete,
            String resamplingKey,
            List<Judgement> judgements,
            Bootstrap bootstrap,
            boolean placement) {
        return calculate(complete, resamplingKey, judgements, true, bootstrap, placement);
    }

    /** Calculates neighbor ratios without spending work on intervals that are not returned. */
    public static List<Ratio> ratios(List<Judgement> judgements) {
        return calculate(true, "", judgements, false, null, false).cells().stream()
                .map(cell -> new Ratio(cell.playerCount(), cell.faction(), cell.ratio()))
                .toList();
    }

    private static RescoringResult calculate(
            boolean complete,
            String resamplingKey,
            List<Judgement> judgements,
            boolean intervals,
            Bootstrap requested,
            boolean placement) {
        var byCount = new TreeMap<Integer, List<Judgement>>();
        judgements.forEach(item -> byCount.computeIfAbsent(item.playerCount(), count -> new ArrayList<>())
                .add(item));
        var cells = new ArrayList<RescoringResult.Cell>();
        var counts = new ArrayList<RescoringResult.Counts>();
        byCount.forEach((playerCount, items) -> {
            var judged = items.stream()
                    .filter(item -> item.verdict() instanceof Rescorer.Verdict.Judged)
                    .toList();
            var eras = judged.stream()
                    .mapToInt(item -> ((Rescorer.Verdict.Judged) item.verdict()).era())
                    .sum();
            counts.add(counts(playerCount, items.size(), judged, eras, placement));
            cells.addAll(cells(playerCount, resamplingKey, judged, intervals, intervals ? requested : null));
        });
        return new RescoringResult(complete, cells, counts);
    }

    private static RescoringResult.Counts counts(
            int playerCount, int cases, List<Judgement> judged, int eras, boolean placement) {
        var mean = judged.isEmpty() ? null : (double) eras / judged.size();
        var placed = judged.stream()
                .map(item -> ((Rescorer.Verdict.Judged) item.verdict()))
                .filter(verdict -> verdict.placement() != null)
                .toList();
        if (placed.isEmpty()) {
            return placement
                    ? new RescoringResult.Counts(playerCount, judged.size(), cases - judged.size(), mean, 0, 0, 0)
                    : new RescoringResult.Counts(playerCount, judged.size(), cases - judged.size(), mean);
        }
        return new RescoringResult.Counts(
                playerCount,
                judged.size(),
                cases - judged.size(),
                mean,
                (int) placed.stream()
                        .filter(verdict -> !winners(verdict.shares())
                                .equals(winners(verdict.placement().controlShares())))
                        .count(),
                (int) placed.stream()
                        .filter(verdict -> winners(verdict.shares()).cardinality() > 1)
                        .count(),
                (int) placed.stream()
                        .filter(verdict -> verdict.placement().fractional())
                        .count());
    }

    private static BitSet winners(List<Integer> shares) {
        var seats = new BitSet();
        for (var seat = 0; seat < shares.size(); seat++) {
            seats.set(seat, shares.get(seat) > 0);
        }
        return seats;
    }

    /** What one faction accumulates over its seated cases, per seed block. */
    private static final class Standing {
        private final BlockSeries placement;
        private final BlockSeries control;
        private final BitSet supporting = new BitSet();

        private Standing(int blocks, boolean placed) {
            this.placement = new BlockSeries(blocks);
            this.control = placed ? new BlockSeries(blocks) : null;
        }
    }

    private static List<RescoringResult.Cell> cells(
            int playerCount, String resamplingKey, List<Judgement> judged, boolean intervals, Bootstrap requested) {
        var seeds = new TreeSet<>(BlockTallies.SEED_ORDER);
        judged.forEach(item -> seeds.add(item.seed()));
        var blockOf = new TreeMap<String, Integer>(BlockTallies.SEED_ORDER);
        seeds.forEach(seed -> blockOf.put(seed, blockOf.size()));
        var standings = new EnumMap<Faction, Standing>(Faction.class);
        for (var item : judged) {
            var block = blockOf.get(item.seed());
            var verdict = (Rescorer.Verdict.Judged) item.verdict();
            for (var seat = 0; seat < item.factions().size(); seat++) {
                var standing = standings.computeIfAbsent(
                        item.factions().get(seat),
                        faction -> new Standing(blockOf.size(), verdict.placement() != null));
                standing.placement.addRatio(block, verdict.shares().get(seat), 1, 0);
                if (standing.control != null) {
                    standing.control.addRatio(
                            block, verdict.placement().controlShares().get(seat), 1, 0);
                }
                standing.supporting.set(block);
            }
        }
        var bootstrap = !intervals || blockOf.size() < 2
                ? null
                : BlockBootstrap.of(blockOf.size(), SplitMix64.seededBy(STREAM, resamplingKey, "" + playerCount));
        var replicates = requested == null || blockOf.size() < 2
                ? Map.<Faction, Replicates>of()
                : replicates(standings, blockOf.size(), requested, playerCount);
        var cells = new ArrayList<RescoringResult.Cell>();
        standings.forEach((faction, standing) ->
                cells.add(cell(playerCount, faction, standing, bootstrap, requested != null, replicates.get(faction))));
        return cells;
    }

    /** The statistics of a faction under every requested resample; placement and control share the plans. */
    private static final class Replicates {
        private final double[] placement;
        private final double[] control;

        private Replicates(double[] placement, double[] control) {
            this.placement = placement;
            this.control = control;
        }
    }

    /**
     * Computes, in one pass over the requested resamples of whole seed blocks, the placement and control ratio of every
     * faction supported by at least two seeds. Only the current plan is held in memory.
     */
    private static Map<Faction, Replicates> replicates(
            Map<Faction, Standing> standings, int blocks, Bootstrap requested, int playerCount) {
        var replicates = new EnumMap<Faction, Replicates>(Faction.class);
        standings.forEach((faction, standing) -> {
            if (standing.supporting.cardinality() >= 2) {
                replicates.put(
                        faction,
                        new Replicates(
                                new double[requested.resamples()],
                                standing.control == null ? null : new double[requested.resamples()]));
            }
        });
        new ResampledBlocks(
                        blocks,
                        requested.resamples(),
                        () -> SplitMix64.seededBy(REQUESTED_STREAM, "" + requested.seed(), "" + playerCount))
                .forEach((resample, plan) -> replicates.forEach((faction, values) -> {
                    var standing = standings.get(faction);
                    values.placement[resample] = ratio(standing.placement, plan, playerCount);
                    if (values.control != null) {
                        values.control[resample] = ratio(standing.control, plan, playerCount);
                    }
                }));
        return replicates;
    }

    private static double ratio(BlockSeries series, int[] plan, int playerCount) {
        return scale(series.numerator(plan), series.denominator(plan), playerCount);
    }

    private static RescoringResult.Cell cell(
            int playerCount,
            Faction faction,
            Standing standing,
            BlockBootstrap bootstrap,
            boolean bootstrapped,
            Replicates replicates) {
        var ratios = standing.placement;
        var ratio = scale(ratios.totalNumerator(), ratios.totalDenominator(), playerCount);
        var interval = bootstrap == null
                ? Optional.<double[]>empty()
                : bootstrap.interval(plan -> scale(ratios.numerator(plan), ratios.denominator(plan), playerCount));
        var lower = interval.map(bounds -> bounds[0]).orElse(ratio);
        var upper = interval.map(bounds -> bounds[1]).orElse(ratio);
        if (standing.control == null) {
            return new RescoringResult.Cell(
                    playerCount,
                    faction,
                    ratio,
                    lower,
                    upper,
                    bootstrapped,
                    percentile(replicates == null ? null : replicates.placement),
                    null,
                    null);
        }
        var controls = standing.control;
        var controlRatio = scale(controls.totalNumerator(), controls.totalDenominator(), playerCount);
        var controlInterval = bootstrap == null
                ? Optional.<double[]>empty()
                : bootstrap.interval(plan -> scale(controls.numerator(plan), controls.denominator(plan), playerCount));
        var control = new RescoringResult.Control(
                controlRatio,
                controlInterval.map(bounds -> bounds[0]).orElse(controlRatio),
                controlInterval.map(bounds -> bounds[1]).orElse(controlRatio),
                percentile(replicates == null ? null : replicates.control));
        var difference = new RescoringResult.Difference(ratio - controlRatio, difference(replicates));
        return new RescoringResult.Cell(
                playerCount,
                faction,
                ratio,
                lower,
                upper,
                bootstrapped,
                percentile(replicates == null ? null : replicates.placement),
                control,
                difference);
    }

    private static RescoringResult.Interval percentile(double[] replicates) {
        if (replicates == null) {
            return null;
        }
        return BlockBootstrap.interval(replicates)
                .map(bounds -> new RescoringResult.Interval(bounds[0], bounds[1]))
                .orElse(null);
    }

    /** The interval of the paired difference: computed within each resample, then taken over the resamples. */
    private static RescoringResult.Interval difference(Replicates replicates) {
        if (replicates == null) {
            return null;
        }
        var differences = new double[replicates.placement.length];
        for (var resample = 0; resample < differences.length; resample++) {
            differences[resample] = replicates.placement[resample] - replicates.control[resample];
        }
        return percentile(differences);
    }

    /** Win shares in sixtieths over the cases a faction was seated in, as a ratio to an even share; NaN without any. */
    private static double scale(long shareUnits, long seated, int playerCount) {
        return seated == 0 ? Double.NaN : (double) shareUnits / seated / Rescorer.SHARE_UNITS * playerCount;
    }
}
