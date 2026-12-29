package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.EraObjectiveEvaluation;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.Faction;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.PlayerGameStateResponse;

class ObjectiveAttributionTest {
    @Test
    void ignoresOtherActorsAndReportsOnlyReasonCounts() {
        var actor = UUID.randomUUID();
        var event = UUID.randomUUID();
        var state = new PlayerGameStateResponse()
                .myFaction(Faction.WEAVERS)
                .myObjectiveEvaluations(List.of(
                        new EraObjectiveEvaluation(1, actor, event, true, EraObjectiveEvaluation.ReasonEnum.QUALIFIED),
                        new EraObjectiveEvaluation(
                                2, UUID.randomUUID(), event, false, EraObjectiveEvaluation.ReasonEnum.CANCELLED)));
        var registry = new SimpleMeterRegistry();
        try {
            ObjectiveAttribution.counters(registry).countTerminal("random", actor, state);
            assertThat(registry.getMeters()).hasSize(1);
            assertThat(registry.get("workbench.objective.evaluations")
                            .tags("reason", "QUALIFIED", "policy", "random", "faction", "WEAVERS")
                            .counter()
                            .count())
                    .isEqualTo(1);
        } finally {
            registry.close();
        }
    }
}
