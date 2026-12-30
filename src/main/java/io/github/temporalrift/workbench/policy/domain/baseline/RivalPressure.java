package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow.ActionRound;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.OutcomeView;

/** One shared sample per decision. Each simulated opponent can support at most one outcome per round. */
final class RivalPressure {
    static final int TRIALS = 64;
    private static final int SHIFT_AFTER_SHIFT = 80;
    private static final int SHIFT_AFTER_OTHER = 55;
    private static final int DECLARED_PREFERENCE = 75;
    private final Map<UUID, int[]> samples = new HashMap<>();

    RivalPressure(EntitledObservation view, ActionRound round, PolicyEntropy entropy) {
        this(view, round.round(), ReversalPlanner.LAST_ROUND, entropy);
    }

    RivalPressure(EntitledObservation view, int first, int last, PolicyEntropy entropy) {
        var outcomes = view.events().stream()
                .filter(e -> !e.stalled())
                .flatMap(e -> e.outcomes().stream())
                .map(OutcomeView::outcomeId)
                .toList();
        if (outcomes.isEmpty()) {
            return;
        }
        outcomes.forEach(id -> samples.put(id, new int[TRIALS]));
        var board = BoardReading.of(view);
        for (var rival : view.otherPlayerIds()) {
            var declared = view.board().declarations().stream()
                    .filter(d -> rival.equals(d.playerId()) && samples.containsKey(d.outcomeId()))
                    .findFirst();
            var preferred = declared.map(d -> d.outcomeId()).orElse(null);
            boolean shifted = board.playedShifterLastRound(rival);
            for (int trial = 0; trial < TRIALS; trial++) {
                sample(trial, first, last, shifted, preferred, outcomes, entropy);
            }
        }
    }

    private void sample(
            int trial,
            int first,
            int last,
            boolean shifted,
            UUID preferred,
            List<UUID> outcomes,
            PolicyEntropy entropy) {
        for (int round = first; round <= last; round++) {
            int likelihood = shifted ? SHIFT_AFTER_SHIFT : SHIFT_AFTER_OTHER;
            shifted = entropy.nextIndex(100) < likelihood;
            if (shifted) {
                UUID target = preferred != null && entropy.nextIndex(100) < DECLARED_PREFERENCE
                        ? preferred
                        : outcomes.get(entropy.nextIndex(outcomes.size()));
                samples.get(target)[trial] += 8 * (1 + entropy.nextIndex(3));
            }
        }
    }

    int at(UUID outcome, int trial) {
        return samples.get(outcome)[trial];
    }
}
