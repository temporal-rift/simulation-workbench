package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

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

/** Projects personal impact against the same rival actions for every candidate in one decision. */
final class EraForecast {
    private final Map<UUID, Goal> goals = new HashMap<>();
    private final Map<UUID, DealtCard> hand;
    private final List<DealtCard> transfers;
    private final UUID locked;
    private final int slots;

    EraForecast(EntitledObservation view, ActionRound round, PolicyEntropy entropy) {
        hand = FactionRecipePolicy.cardsById(view);
        transfers = round.cards().stream()
                .map(c -> c.card())
                .distinct()
                .filter(c -> TransferSequence.magnitude(c) > 0)
                .toList();
        locked = BoardReading.of(view).rewriteOutcome();
        slots = ReversalPlanner.LAST_ROUND - round.round();
        Map<UUID, int[]> copies = new HashMap<>();
        var pressure = new RivalPressure(view, round.round(), ReversalPlanner.LAST_ROUND, entropy, copies);
        for (var event : view.events()) {
            if (!event.stalled()) {
                project(event, pressure, copies);
            }
        }
    }

    private void project(EventView event, RivalPressure pressure, Map<UUID, int[]> copies) {
        int opening = ReversalPlanner.opening(event);
        var outcomes = event.outcomes();
        int[] refs = IntStream.range(0, outcomes.size())
                .filter(i -> outcomes.get(i).printedWeight() == opening)
                .toArray();
        var ids = outcomes.stream().map(OutcomeView::outcomeId).toList();
        for (var outcome : outcomes) {
            var id = outcome.outcomeId();
            if (outcome.printedWeight() < opening && (locked == null || locked.equals(id))) {
                goals.put(id, new Goal(ids, samples(outcomes, outcome, refs, pressure, copies.get(id))));
            }
        }
    }

    private static List<Sample> samples(
            List<OutcomeView> outcomes, OutcomeView target, int[] refs, RivalPressure pressure, int[] copies) {
        var samples = new ArrayList<Sample>();
        int targetIndex = outcomes.indexOf(target);
        for (int trial = 0; trial < RivalPressure.TRIALS; trial++) {
            var weights = new int[outcomes.size()];
            for (int i = 0; i < weights.length; i++) {
                var outcome = outcomes.get(i);
                var id = outcome.outcomeId();
                weights[i] =
                        pressure.removed(id, trial) ? -1 : Math.max(0, outcome.knownWeight() + pressure.at(id, trial));
            }
            var scenario = new TransferSequence(targetIndex, weights, refs);
            if (weights[targetIndex] >= 0
                    && !scenario.leads()
                    && IntStream.of(refs).allMatch(r -> weights[r] >= 0)) {
                samples.add(new Sample(scenario, copies == null ? 0 : copies[trial]));
            }
        }
        return samples;
    }

    int bonus(PlayCard card, PlaySpecial special) {
        UUID id = locked;
        if (special != null
                && special.action() == SpecialAction.REWRITE
                && special.target() instanceof Target.EventOutcome pair) {
            id = pair.outcomeId();
        }
        var goal = goals.get(id);
        if (goal == null) {
            return 0;
        }
        boolean mimic = special != null && special.action() == SpecialAction.MIMIC;
        UUID spent = card == null ? null : card.cardInstanceId();
        int source = card != null && card.target() instanceof Target.OutcomePair pair
                ? goal.ids().indexOf(pair.sourceOutcomeId())
                : -1;
        int amount = inward(card, id) ? TransferSequence.magnitude(hand.get(spent)) : 0;
        int wins = 0;
        for (var sample : goal.samples()) {
            var projected = sample.base().move(amount, source);
            if (mimic) {
                projected = projected.move(sample.copy(), -1);
            }
            if (projected.reachable(transfers, spent, slots)) {
                wins++;
            }
        }
        // Replace the unconditional Mimic preference. A missed copy contributes no transfer.
        return 6 * wins - (mimic ? 60 : 0);
    }

    private static boolean inward(PlayCard card, UUID id) {
        return card != null
                && switch (card.target()) {
                    case Target.EventOutcome pair -> id.equals(pair.outcomeId());
                    case Target.OutcomePair pair -> id.equals(pair.targetOutcomeId());
                    default -> false;
                };
    }

    private record Sample(TransferSequence base, int copy) {}

    private record Goal(List<UUID> ids, List<Sample> samples) {}
}
