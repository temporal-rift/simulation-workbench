package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.temporalrift.workbench.policy.domain.decision.Candidate.PlayCard;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate.PlaySpecial;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.DealtCard;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow.ActionRound;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.EventView;
import io.github.temporalrift.workbench.policy.domain.observation.OutcomeView;
import io.github.temporalrift.workbench.shared.game.SpecialAction;

/** Estimates prospective personal impact from the current observation, never from a live game branch. */
final class ReversalForecast {
    private static final int NO_REFERENCE = -1;
    private final Map<UUID, int[]> deficits = new HashMap<>();
    private final Map<UUID, List<UUID>> leaders = new HashMap<>();
    private final Map<UUID, DealtCard> hand;
    private final ActionRound round;
    private final UUID locked;

    ReversalForecast(EntitledObservation view, ActionRound round, PolicyEntropy entropy) {
        this.round = round;
        hand = FactionRecipePolicy.cardsById(view);
        locked = BoardReading.of(view).rewriteOutcome();
        var pressure = new RivalPressure(view, round, entropy);
        view.events().stream().filter(e -> !e.stalled()).forEach(e -> project(e, pressure));
    }

    private void project(EventView event, RivalPressure pressure) {
        int opening = ReversalPlanner.opening(event);
        var references = event.outcomes().stream()
                .filter(o -> o.printedWeight() == opening)
                .toList();
        var ids = references.stream().map(OutcomeView::outcomeId).toList();
        int[] strongest = strongestReferences(references, pressure);
        for (var target : event.outcomes()) {
            if (target.printedWeight() < opening) {
                var id = target.outcomeId();
                var gaps = new int[strongest.length];
                for (int i = 0; i < gaps.length; i++) {
                    gaps[i] = pressure.removed(id, i) || strongest[i] == NO_REFERENCE
                            ? -1
                            : strongest[i] - Math.max(0, target.knownWeight() + pressure.at(id, i));
                }
                leaders.put(id, ids);
                deficits.put(id, gaps);
            }
        }
    }

    private static int[] strongestReferences(List<OutcomeView> references, RivalPressure pressure) {
        int[] strongest = new int[RivalPressure.TRIALS];
        Arrays.fill(strongest, NO_REFERENCE);
        for (var reference : references) {
            for (int i = 0; i < strongest.length; i++) {
                if (!pressure.removed(reference.outcomeId(), i)) {
                    int weight = Math.max(0, reference.knownWeight() + pressure.at(reference.outcomeId(), i));
                    strongest[i] = Math.max(strongest[i], weight);
                }
            }
        }
        return strongest;
    }

    int bonus(PlayCard card, PlaySpecial special) {
        UUID goal = locked;
        if (goal == null
                && special != null
                && special.action() == SpecialAction.REWRITE
                && special.target() instanceof Target.EventOutcome pair) {
            goal = pair.outcomeId();
        }
        if (card == null || !deficits.containsKey(goal) || !goal.equals(destination(card.target()))) {
            return 0;
        }
        var references = leaders.get(goal);
        var dealt = hand.get(card.cardInstanceId());
        int count = references.size();
        if (card.target() instanceof Target.OutcomePair pair && !references.contains(pair.sourceOutcomeId())) {
            count = Math.max(2, count);
        }
        int direct = ReversalPlanner.strength(dealt, count);
        if (direct == 0) {
            return 0;
        }
        int future = ReversalPlanner.capacity(round, references.size(), dealt.cardInstanceId());
        return 2 * decisiveTrials(deficits.get(goal), direct + future);
    }

    private static UUID destination(Target target) {
        return switch (target) {
            case Target.EventOutcome pair -> pair.outcomeId();
            case Target.OutcomePair pair -> pair.targetOutcomeId();
            default -> null;
        };
    }

    static int decisiveTrials(int[] deficits, int support) {
        int wins = 0;
        for (int gap : deficits) {
            if (gap >= 0 && support > gap) {
                wins++;
            }
        }
        return wins;
    }
}
