package io.github.temporalrift.workbench.analysis.domain.report;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.temporalrift.workbench.analysis.domain.AnalysisVersion;
import io.github.temporalrift.workbench.analysis.domain.fact.CaseFacts;
import io.github.temporalrift.workbench.analysis.domain.fact.SeatFacts;
import io.github.temporalrift.workbench.analysis.domain.statistics.BlockBootstrap;
import io.github.temporalrift.workbench.analysis.domain.statistics.BlockSeries;
import io.github.temporalrift.workbench.analysis.domain.statistics.ResampledBlocks;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.random.SplitMix64;

/** Compares the recorded placement winners with the highest-total winners from those same games. */
final class PlacementControl {

    private static final int RESAMPLES = 20_000;
    // Sixty is divisible by every possible winner count in a three- to five-seat game.
    private static final int SHARE_UNITS = 60;

    private PlacementControl() {}

    static List<Metric> metrics(
            CohortKey key,
            Set<Faction> factions,
            Map<String, List<CaseFacts>> games,
            List<String> seeds,
            AnalysisVersion analysis) {
        var standings = new EnumMap<Faction, PairedTally>(Faction.class);
        factions.forEach(faction -> standings.put(faction, new PairedTally(seeds.size())));
        for (var block = 0; block < seeds.size(); block++) {
            for (var game : games.get(seeds.get(block))) {
                count(game, key.seatIndex(), block, standings);
            }
        }
        standings.values().forEach(PairedTally::allocateReplicates);
        if (standings.values().stream().anyMatch(tally -> tally.controlReplicates != null)) {
            new ResampledBlocks(
                            seeds.size(),
                            RESAMPLES,
                            () -> SplitMix64.seededBy("report-placement-control", analysis.seedText(), key.text()))
                    .forEach((resample, plan) ->
                            standings.values().forEach(tally -> tally.recordReplicate(resample, plan)));
        }
        var result = new ArrayList<Metric>();
        standings.forEach((faction, tally) -> {
            result.add(metric("faction_control_win_rate", faction, tally.control, tally.controlReplicates));
            result.add(metric("faction_win_rate_difference", faction, tally.difference, tally.differenceReplicates));
        });
        return result;
    }

    private static void count(CaseFacts game, Integer seatIndex, int block, Map<Faction, PairedTally> standings) {
        // Find the control winner across the whole game, even when the cohort counts only one seat.
        var best = game.seats().stream().mapToInt(SeatFacts::score).max().orElseThrow();
        var tied =
                (int) game.seats().stream().filter(seat -> seat.score() == best).count();
        for (var seat : game.seats()) {
            if (seatIndex == null || seat.seat() == seatIndex) {
                var control = seat.score() == best ? SHARE_UNITS / tied : 0;
                var placement = seat.won() ? SHARE_UNITS / game.game().winners() : 0;
                standings.get(seat.faction()).add(block, control, placement - control);
            }
        }
    }

    private static Metric metric(String name, Faction faction, BlockSeries series, double[] replicates) {
        var denominator = series.totalDenominator();
        var numerator = (double) series.totalNumerator() / SHARE_UNITS;
        var status = MetricStatus.NO_DATA;
        if (denominator != 0) {
            status = replicates == null ? MetricStatus.INSUFFICIENT_SAMPLE : MetricStatus.AVAILABLE;
        }
        var interval = replicates == null
                ? null
                : BlockBootstrap.interval(replicates)
                        .map(bounds -> new Interval(Precision.round(bounds[0]), Precision.round(bounds[1])))
                        .orElse(null);
        return new Metric(
                name,
                MetricStatistic.RATE,
                Dimensions.of(faction),
                "seat-games",
                denominator == 0 ? null : Precision.round(numerator / denominator),
                Precision.round(numerator),
                denominator,
                status,
                interval,
                0);
    }

    private static final class PairedTally {
        private final BlockSeries control;
        private final BlockSeries difference;
        private int supportingBlocks;
        private int lastBlock = -1;
        private double[] controlReplicates;
        private double[] differenceReplicates;

        private PairedTally(int blocks) {
            control = new BlockSeries(blocks);
            difference = new BlockSeries(blocks);
        }

        private void add(int block, int controlShare, int deltaShare) {
            control.addRatio(block, controlShare, 1, 0);
            difference.addRatio(block, deltaShare, 1, 0);
            if (lastBlock != block) {
                supportingBlocks++;
                lastBlock = block;
            }
        }

        private void allocateReplicates() {
            if (supportingBlocks >= 2) {
                controlReplicates = new double[RESAMPLES];
                differenceReplicates = new double[RESAMPLES];
            }
        }

        private void recordReplicate(int resample, int[] plan) {
            if (controlReplicates != null) {
                controlReplicates[resample] = control.ratio(plan) / SHARE_UNITS;
                differenceReplicates[resample] = difference.ratio(plan) / SHARE_UNITS;
            }
        }
    }
}
