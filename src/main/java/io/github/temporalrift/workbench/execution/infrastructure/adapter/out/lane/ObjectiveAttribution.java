package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane;

import java.util.UUID;

import io.micrometer.core.instrument.MeterRegistry;

import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.PlayerGameStateResponse;

/** Aggregate only terminal, actor-owned outcomes. No identities or coordinates are metric labels. */
@FunctionalInterface
public interface ObjectiveAttribution {
    ObjectiveAttribution NONE = (_, _, _) -> {};

    void countTerminal(String policy, UUID actor, PlayerGameStateResponse state);

    static ObjectiveAttribution counters(MeterRegistry registry) {
        return (policy, actor, state) -> {
            String faction = state.getMyFaction().name();
            var evaluations = state.getMyObjectiveEvaluations();
            if (evaluations == null) {
                return;
            }
            for (var evaluation : evaluations) {
                if (actor.equals(evaluation.getPlayerId())) {
                    registry.counter(
                                    "workbench.objective.evaluations",
                                    "policy",
                                    policy,
                                    "faction",
                                    faction,
                                    "reason",
                                    evaluation.getReason().name())
                            .increment();
                }
            }
        };
    }
}
