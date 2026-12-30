package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow.ActionRound;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow.Declaration;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.EventView;
import io.github.temporalrift.workbench.policy.domain.observation.OutcomeView;
import io.github.temporalrift.workbench.shared.game.Faction;

/** Relative confidence in a target, computed once per decision before comparing alternatives. */
final class FactionForecast {
    private final Map<UUID, Integer> confidence = new HashMap<>();

    static boolean applies(EntitledObservation view) {
        if (view.window() instanceof Declaration) {
            return view.faction() == Faction.ACTIVISTS;
        }
        return view.window() instanceof ActionRound round
                && switch (view.faction()) {
                    case ERASERS -> round.round() == 2;
                    case PROPHETS, WEAVERS -> round.round() < 3;
                    default -> false;
                };
    }

    FactionForecast(EntitledObservation view, PolicyEntropy entropy) {
        int round = view.window() instanceof ActionRound action ? action.round() : 1;
        // Annihilate precedes this round's shifts. Estimate only past support hidden by coarse bands.
        boolean erasing = view.faction() == Faction.ERASERS;
        var pressure = erasing
                ? new RivalPressure(view, 1, round - 1, entropy)
                : new RivalPressure(view, round, ReversalPlanner.LAST_ROUND, entropy);
        for (var event : view.events()) {
            if (!event.stalled()) {
                project(event, pressure, view.faction());
            }
        }
    }

    private void project(EventView event, RivalPressure pressure, Faction faction) {
        for (var outcome : event.outcomes()) {
            int favorable = 0;
            for (int trial = 0; trial < RivalPressure.TRIALS; trial++) {
                if (favorable(event, outcome, pressure, trial, faction)) {
                    favorable++;
                }
            }
            confidence.put(outcome.outcomeId(), favorable);
        }
    }

    private static boolean favorable(
            EventView event, OutcomeView target, RivalPressure pressure, int trial, Faction faction) {
        if (pressure.removed(target.outcomeId(), trial)) {
            return false;
        }
        int weight = projected(target, pressure, trial, faction);
        if (faction == Faction.ACTIVISTS) {
            // Reserve room for a personal shift after rival support.
            return weight + 16 <= 90;
        }
        for (var other : event.outcomes()) {
            if (!other.outcomeId().equals(target.outcomeId())
                    && !pressure.removed(other.outcomeId(), trial)
                    && projected(other, pressure, trial, faction) >= weight) {
                return false;
            }
        }
        return true;
    }

    private static int projected(OutcomeView outcome, RivalPressure pressure, int trial, Faction faction) {
        if (faction == Faction.ERASERS && outcome.scannedWeight() != null) {
            return outcome.knownWeight();
        }
        return outcome.knownWeight() + pressure.at(outcome.outcomeId(), trial);
    }

    int confidence(UUID outcome) {
        return confidence.getOrDefault(outcome, 0);
    }
}
