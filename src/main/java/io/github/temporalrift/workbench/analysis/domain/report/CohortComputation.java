package io.github.temporalrift.workbench.analysis.domain.report;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.ToDoubleFunction;

import io.github.temporalrift.workbench.analysis.domain.AnalysisVersion;
import io.github.temporalrift.workbench.analysis.domain.fact.CaseFacts;
import io.github.temporalrift.workbench.analysis.domain.game.AnalyzedCase;
import io.github.temporalrift.workbench.analysis.domain.statistics.BlockBootstrap;
import io.github.temporalrift.workbench.analysis.domain.statistics.BlockSeries;
import io.github.temporalrift.workbench.shared.execution.FailureCode;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.random.SplitMix64;

/**
 * One cohort's tallies and resampling plans. The report reads its metrics from it, and an evaluation derives further
 * values from the same series under the same plans, so a derived value's interval is its own. Game metrics resample
 * the seeds that have games; {@code failure_share} resamples the seeds that have finished cases, so a seed whose
 * cases all failed counts there and nowhere else.
 */
public final class CohortComputation {

    /**
     * A statistic's point estimate and its value under each resampling plan.
     *
     * @param blocks how many seed blocks the cohort resampled; two cohorts share plans only when these are equal
     * @param values null when the cohort has too few blocks to resample
     */
    public record Replicates(double point, int blocks, double[] values) {

        @Override
        public boolean equals(Object other) {
            return other instanceof Replicates(double otherPoint, int otherBlocks, double[] otherValues)
                    && Double.compare(point, otherPoint) == 0
                    && blocks == otherBlocks
                    && Arrays.equals(values, otherValues);
        }

        @Override
        public int hashCode() {
            return Objects.hash(point, blocks, Arrays.hashCode(values));
        }

        @Override
        public String toString() {
            return "Replicates[point=" + point + ", blocks=" + blocks + ", values=" + Arrays.toString(values) + "]";
        }
    }

    /** A derived value with the status and interval a report metric would carry. */
    public record Estimate(Double value, MetricStatus status, Interval interval) {}

    /** The seed blocks, resampling plans and tallies of {@code failure_share}. */
    private record FailureBlocks(
            FailureShare share, int blocks, BlockBootstrap bootstrap, List<MetricHeader> headers) {}

    private final CohortKey key;
    private final List<AnalyzedCase> members;
    private final Map<String, List<CaseFacts>> games;
    private final int eligibleGames;
    private final List<MetricDefinition> definitions;
    private final BlockTallies tallies;
    private final BlockBootstrap bootstrap;
    private final FailureBlocks failure;

    private CohortComputation(
            CohortKey key,
            List<AnalyzedCase> members,
            Map<String, List<CaseFacts>> games,
            List<MetricDefinition> definitions,
            BlockTallies tallies,
            BlockBootstrap bootstrap,
            FailureBlocks failure) {
        this.key = key;
        this.members = members;
        this.games = games;
        this.eligibleGames = games.values().stream().mapToInt(List::size).sum();
        this.definitions = definitions;
        this.tallies = tallies;
        this.bootstrap = bootstrap;
        this.failure = failure;
    }

    /**
     * @param failureCodes the codes that occur anywhere in the run, which every seat-pooling cohort lists
     */
    public static CohortComputation of(
            CohortKey key,
            List<AnalyzedCase> cases,
            Map<UUID, CaseFacts> facts,
            Vocabulary vocabulary,
            Set<FailureCode> failureCodes,
            AnalysisVersion analysis) {
        return ofMembers(key, cases.stream().filter(key::contains).toList(), facts, vocabulary, failureCodes, analysis);
    }

    /** The same for a cohort whose member cases the caller already selected, in case order. */
    public static CohortComputation ofMembers(
            CohortKey key,
            List<AnalyzedCase> members,
            Map<UUID, CaseFacts> facts,
            Vocabulary vocabulary,
            Set<FailureCode> failureCodes,
            AnalysisVersion analysis) {
        var games = new LinkedHashMap<String, List<CaseFacts>>();
        members.stream()
                .filter(AnalyzedCase::succeeded)
                .forEach(member -> Optional.ofNullable(facts.get(member.caseId()))
                        .ifPresent(caseFacts -> games.computeIfAbsent(member.seed(), seed -> new ArrayList<>())
                                .add(caseFacts)));
        var definitions = new ArrayList<>(MetricCatalog.definitions(key, vocabulary));
        if (analysis.reportsPlacementDiagnostics()) {
            MetricCatalog.suppressionMetrics(definitions, vocabulary, key);
        }
        var tallies = BlockTallies.collect(definitions, games, key.seatIndex());
        var stream = SplitMix64.seededBy("report", analysis.resamplingKey(), analysis.seedText(), key.text());
        var bootstrap = resamples(tallies.seeds().size(), stream);
        var failure = analysis.reportsFailureShare() && key.seatIndex() == null
                ? failureBlocks(key, members, failureCodes, analysis)
                : null;
        return new CohortComputation(key, members, games, definitions, tallies, bootstrap, failure);
    }

    private static FailureBlocks failureBlocks(
            CohortKey key, List<AnalyzedCase> members, Set<FailureCode> failureCodes, AnalysisVersion analysis) {
        var finished = members.stream().filter(AnalyzedCase::finished).toList();
        var seeds = new TreeSet<>(BlockTallies.SEED_ORDER);
        finished.forEach(finishedCase -> seeds.add(finishedCase.seed()));
        var blocks = List.copyOf(seeds);
        var stream = SplitMix64.seededBy("report", analysis.resamplingKey(), analysis.seedText(), key.text());
        return new FailureBlocks(
                FailureShare.collect(blocks, finished),
                blocks.size(),
                resamples(blocks.size(), stream),
                FailureShare.headers(failureCodes));
    }

    private static BlockBootstrap resamples(int blocks, SplitMix64 stream) {
        return blocks < 2 ? null : BlockBootstrap.of(blocks, stream);
    }

    public CohortKey key() {
        return key;
    }

    /** The cohort as a report lists it. */
    public Cohort cohort() {
        return cohort(List.of());
    }

    Cohort cohortWithPlacementControl(Set<Faction> factions, AnalysisVersion analysis) {
        return cohort(PlacementControl.metrics(key, factions, games, tallies.seeds(), analysis));
    }

    private Cohort cohort(List<Metric> additionalMetrics) {
        var blocks = tallies.seeds().size();
        var metrics = new ArrayList<Metric>();
        for (var index = 0; index < definitions.size(); index++) {
            var definition = definitions.get(index);
            metrics.add(ReportCalculator.metric(
                    new MetricHeader(
                            definition.name(), definition.statistic(), definition.dimensions(), definition.unit()),
                    tallies.series(index),
                    blocks,
                    bootstrap));
        }
        if (failure != null) {
            failure.headers()
                    .forEach(header -> metrics.add(ReportCalculator.metric(
                            header,
                            failureSeries(header.dimensions().failureCode()),
                            failure.blocks(),
                            failure.bootstrap())));
        }
        metrics.addAll(additionalMetrics);
        return new Cohort(key, CaseCounts.of(members), eligibleGames, blocks, metrics);
    }

    /** The series of a game or seat metric of the catalog, absent when the cohort does not list it. */
    public Optional<BlockSeries> series(String name, Dimensions dimensions) {
        for (var index = 0; index < definitions.size(); index++) {
            var definition = definitions.get(index);
            if (definition.name().equals(name) && definition.dimensions().equals(dimensions)) {
                return Optional.of(tallies.series(index));
            }
        }
        return Optional.empty();
    }

    /**
     * The series of a game or seat metric of the catalog counted over some seats of the cohort's games only. It has
     * the blocks of the cohort's other series, so the cohort's plans resample it together with them; a game metric
     * ignores the seats. Absent when the cohort does not list the metric.
     *
     * @param seatIndices the seats to count
     */
    public Optional<BlockSeries> seatSeries(String name, Dimensions dimensions, Set<Integer> seatIndices) {
        return definition(name, dimensions)
                .map(definition -> BlockTallies.collectSeats(List.of(definition), games, seatIndices)
                        .series(0));
    }

    private Optional<MetricDefinition> definition(String name, Dimensions dimensions) {
        return definitions.stream()
                .filter(definition -> definition.name().equals(name)
                        && definition.dimensions().equals(dimensions))
                .findFirst();
    }

    /**
     * The series of {@code failure_share} for a code, or for every code when null; absent in a cohort that does not
     * pool seats.
     */
    public Optional<BlockSeries> failureShare(FailureCode code) {
        return failure == null ? Optional.empty() : Optional.of(failureSeries(code));
    }

    private BlockSeries failureSeries(FailureCode code) {
        return code == null ? failure.share().all() : failure.share().of(code);
    }

    /**
     * Value, status and interval of a statistic over the game series that the plans define; {@code NaN} at the point
     * estimate means the cohort has no data for it.
     */
    public Estimate estimate(ToDoubleFunction<int[]> statistic) {
        return estimate(statistic, tallies.seeds().size(), bootstrap);
    }

    /** The same for a statistic over the {@code failure_share} series, under the plans of the finished seeds. */
    public Estimate failureEstimate(ToDoubleFunction<int[]> statistic) {
        return failure == null
                ? new Estimate(null, MetricStatus.NO_DATA, null)
                : estimate(statistic, failure.blocks(), failure.bootstrap());
    }

    /**
     * The statistic at the point estimate and under every plan of the game series, for comparing it with the same
     * statistic of another cohort that resampled the same seeds under the same plans.
     */
    public Replicates replicates(ToDoubleFunction<int[]> statistic) {
        return replicates(statistic, tallies.seeds().size(), bootstrap);
    }

    /** The same for a statistic over the {@code failure_share} series. */
    public Replicates failureReplicates(ToDoubleFunction<int[]> statistic) {
        return failure == null
                ? new Replicates(Double.NaN, 0, null)
                : replicates(statistic, failure.blocks(), failure.bootstrap());
    }

    private static Replicates replicates(ToDoubleFunction<int[]> statistic, int blocks, BlockBootstrap resamples) {
        return new Replicates(
                statistic.applyAsDouble(BlockBootstrap.identity(blocks)),
                blocks,
                resamples == null ? null : resamples.replicates(statistic));
    }

    private static Estimate estimate(ToDoubleFunction<int[]> statistic, int blocks, BlockBootstrap resamples) {
        var point = statistic.applyAsDouble(BlockBootstrap.identity(blocks));
        if (Double.isNaN(point)) {
            return new Estimate(null, MetricStatus.NO_DATA, null);
        }
        if (resamples == null) {
            return new Estimate(Precision.round(point), MetricStatus.INSUFFICIENT_SAMPLE, null);
        }
        var interval = resamples
                .interval(statistic)
                .map(bounds -> new Interval(Precision.round(bounds[0]), Precision.round(bounds[1])))
                .orElse(null);
        return new Estimate(Precision.round(point), MetricStatus.AVAILABLE, interval);
    }
}
