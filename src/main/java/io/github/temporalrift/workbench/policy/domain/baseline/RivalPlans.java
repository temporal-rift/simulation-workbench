package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.OutcomeView;
import io.github.temporalrift.workbench.shared.game.Faction;

/** Possible commitments consistent with public evidence. No seat assignment enters the forecast. */
final class RivalPlans {
    record Plan(Faction role, UUID goal, UUID source, boolean shifted) {}

    private final List<UUID> leaders = new ArrayList<>();
    private final List<Plan> reversals = new ArrayList<>();
    private final List<Faction> unknown = new ArrayList<>(List.of(Faction.values()));
    private final List<Boolean> signals = new ArrayList<>();
    private final List<Plan> declarations = new ArrayList<>();
    private final UUID link;
    private final UUID exposed;

    RivalPlans(EntitledObservation view, List<OutcomeView> live) {
        var board = BoardReading.of(view);
        unknown.remove(view.faction());
        link = live.stream()
                .map(OutcomeView::outcomeId)
                .filter(board::isPublicLink)
                .findFirst()
                .orElse(null);
        exposed = leader(live).outcomeId();
        for (var event : view.events()) {
            if (!event.stalled() && !event.outcomes().isEmpty()) {
                leaders.add(leader(event.outcomes()).outcomeId());
                var top = event.outcomes().stream()
                        .max(Comparator.comparingInt(OutcomeView::printedWeight))
                        .orElseThrow();
                event.outcomes().stream()
                        .filter(o -> o.printedWeight() < top.printedWeight())
                        .max(Comparator.comparingInt(OutcomeView::printedWeight))
                        .ifPresent(o ->
                                reversals.add(new Plan(Faction.REVISIONISTS, o.outcomeId(), top.outcomeId(), false)));
            }
        }
        for (var player : view.otherPlayerIds()) {
            boolean shifted = board.playedShifterLastRound(player);
            var declared = view.board().declarations().stream()
                    .filter(d -> d.playerId().equals(player))
                    .findFirst();
            if (declared.isPresent()) {
                declarations.add(new Plan(Faction.ACTIVISTS, declared.get().outcomeId(), null, shifted));
                unknown.remove(Faction.ACTIVISTS);
            } else {
                signals.add(shifted);
            }
        }
    }

    private static OutcomeView leader(List<OutcomeView> outcomes) {
        return outcomes.stream().max(Comparator.comparingInt(BoardReading::key)).orElseThrow();
    }

    List<Plan> sample(PolicyEntropy entropy) {
        var plans = new ArrayList<>(declarations);
        var available = new ArrayList<>(unknown);
        var remaining = new ArrayList<>(signals);
        while (!remaining.isEmpty()) {
            boolean shifted = remaining.remove(entropy.nextIndex(remaining.size()));
            var role = link != null && available.contains(Faction.WEAVERS)
                    ? Faction.WEAVERS
                    : available.get(entropy.nextIndex(available.size()));
            available.remove(role);
            plans.add(plan(role, shifted, entropy));
        }
        return plans;
    }

    private Plan plan(Faction role, boolean shifted, PolicyEntropy entropy) {
        if (role == Faction.REVISIONISTS && !reversals.isEmpty()) {
            var choice = reversals.get(entropy.nextIndex(reversals.size()));
            return new Plan(role, choice.goal(), choice.source(), shifted);
        }
        UUID goal = switch (role) {
            case ERASERS -> exposed;
            case WEAVERS -> link != null ? link : leaders.get(entropy.nextIndex(leaders.size()));
            case PROPHETS -> leaders.get(entropy.nextIndex(leaders.size()));
            default -> null;
        };
        return new Plan(role, goal, null, shifted);
    }
}
