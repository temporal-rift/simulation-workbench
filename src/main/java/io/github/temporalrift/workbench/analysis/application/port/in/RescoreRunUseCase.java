package io.github.temporalrift.workbench.analysis.application.port.in;

import java.util.List;
import java.util.UUID;

import io.github.temporalrift.workbench.analysis.domain.scoring.RescoringCalculator;
import io.github.temporalrift.workbench.analysis.domain.scoring.RescoringResult;
import io.github.temporalrift.workbench.analysis.domain.scoring.ScoringEngine;

/** Re-scores the score reasons recorded in a run's cases under another scoring engine, storing nothing. */
public interface RescoreRunUseCase {

    RescoringResult handle(Query query);

    /** Which seeds of the run are used, by zero-based position in the run's ascending list of distinct seeds. */
    enum SeedSelection {
        ALL,
        EVEN,
        ODD
    }

    /**
     * @param seeds the seeds used, or {@code null} for all
     * @param bootstrap the requested block-bootstrap intervals, or {@code null} for none
     */
    record Query(
            UUID runId,
            ScoringEngine engine,
            String variantLabel,
            String tableId,
            List<String> sweep,
            SeedSelection seeds,
            RescoringCalculator.Bootstrap bootstrap) {

        public Query {
            seeds = seeds == null ? SeedSelection.ALL : seeds;
        }

        public Query(UUID runId, ScoringEngine engine, String variantLabel, String tableId, List<String> sweep) {
            this(runId, engine, variantLabel, tableId, sweep, SeedSelection.ALL, null);
        }

        public Query(UUID runId, ScoringEngine engine, String variantLabel, String tableId) {
            this(runId, engine, variantLabel, tableId, null);
        }
    }
}
