package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow.ActionRound;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.OutcomeView;
import io.github.temporalrift.workbench.shared.game.Faction;

/** One shared sample per decision. Each simulated opponent can support at most one outcome per round. */
final class RivalPressure {
    static final int TRIALS = 64;
    private static final int COMMITMENT_PREFERENCE = 75;
    private final UUID[] removed = new UUID[TRIALS];
    private final Map<UUID, int[]> samples = new HashMap<>();

    RivalPressure(EntitledObservation view, ActionRound round, PolicyEntropy entropy) {
        this(view, round.round(), ReversalPlanner.LAST_ROUND, entropy);
    }

    RivalPressure(EntitledObservation view, int first, int last, PolicyEntropy entropy) {
        var live = view.events().stream()
                .filter(e -> !e.stalled())
                .flatMap(e -> e.outcomes().stream())
                .toList();
        if (live.isEmpty()) {
            return;
        }
        var outcomes = live.stream().map(OutcomeView::outcomeId).toList();
        outcomes.forEach(id -> samples.put(id, new int[TRIALS]));
        var hypotheses = new RivalPlans(view, live);
        for (int trial = 0; trial < TRIALS; trial++) {
            var plans = hypotheses.sample(entropy);
            if (first <= 2 && last >= 2) {
                removed[trial] = erasure(plans);
            }
            for (var plan : plans) {
                sample(trial, first, last, plan, outcomes, entropy);
            }
        }
    }

    private static UUID erasure(List<RivalPlans.Plan> plans) {
        UUID target = null;
        UUID writing = null;
        for (var plan : plans) {
            if (plan.role() == Faction.ERASERS) {
                target = plan.goal();
            } else if (plan.role() == Faction.PROPHETS) {
                writing = plan.goal();
            }
        }
        return target != null && !target.equals(writing) ? target : null;
    }

    private void sample(
            int trial, int first, int last, RivalPlans.Plan plan, List<UUID> outcomes, PolicyEntropy entropy) {
        boolean shifted = plan.shifted();
        for (int round = first; round <= last; round++) {
            var rates = RivalRates.forRound(round, shifted);
            int draw = entropy.nextIndex(100);
            shifted = rates.shifter(draw);
            if (shifted) {
                shift(trial, plan, outcomes, entropy, draw < rates.support());
            }
        }
    }

    private void shift(int trial, RivalPlans.Plan plan, List<UUID> outcomes, PolicyEntropy entropy, boolean support) {
        boolean committed = support
                && plan.role() != Faction.ERASERS
                && samples.containsKey(plan.goal())
                && entropy.nextIndex(100) < COMMITMENT_PREFERENCE;
        UUID target = committed ? plan.goal() : outcomes.get(entropy.nextIndex(outcomes.size()));
        int amount = 8 * (1 + entropy.nextIndex(3));
        samples.get(target)[trial] += support ? amount : -amount;
        if (committed && plan.source() != null) {
            samples.get(plan.source())[trial] -= amount;
        }
    }

    boolean removed(UUID outcome, int trial) {
        return outcome.equals(removed[trial]);
    }

    int at(UUID outcome, int trial) {
        return samples.get(outcome)[trial];
    }
}
