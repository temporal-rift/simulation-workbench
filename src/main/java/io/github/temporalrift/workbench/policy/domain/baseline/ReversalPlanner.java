package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import io.github.temporalrift.workbench.policy.domain.decision.Candidate.PlayCard;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate.PlaySpecial;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.DealtCard;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow.ActionRound;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.EventView;
import io.github.temporalrift.workbench.policy.domain.observation.OutcomeView;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableCard;
import io.github.temporalrift.workbench.shared.game.CardType;
import io.github.temporalrift.workbench.shared.game.SpecialAction;

/** Projects personal support using only the open hand. All values are preferences, not settlement weights. */
final class ReversalPlanner {
    static final int LAST_ROUND = 3;
    private static final int FAVORITE_RISK = 32;
    private static final int COMMITMENT_RISK = 24;
    private final Map<UUID, Integer> adjustments = new HashMap<>();
    private final Set<UUID> openingLeaders = new HashSet<>();
    private final Map<UUID, DealtCard> hand;
    private final UUID lockedEvent;

    ReversalPlanner(EntitledObservation view, ActionRound round) {
        var board = BoardReading.of(view);
        hand = FactionRecipePolicy.cardsById(view);
        lockedEvent = board.rewriteOutcome() == null ? null : board.eventOf(board.rewriteOutcome());
        int highest = view.events().stream()
                .filter(e -> !e.stalled())
                .mapToInt(ReversalPlanner::opening)
                .max()
                .orElse(0);
        for (var event : view.events()) {
            if (!event.stalled()) {
                assess(event, round, board, highest);
            }
        }
    }

    static int opening(EventView event) {
        return event.outcomes().stream()
                .mapToInt(OutcomeView::printedWeight)
                .max()
                .orElse(0);
    }

    private void assess(EventView event, ActionRound round, BoardReading board, int highest) {
        int top = opening(event);
        var leaders =
                event.outcomes().stream().filter(o -> o.printedWeight() == top).toList();
        leaders.forEach(o -> openingLeaders.add(o.outcomeId()));
        if (lockedEvent != null) {
            return;
        }
        int capacity = capacity(round, leaders.size());
        boolean contested = event.outcomes().stream()
                .anyMatch(o -> board.isDeclaredByOther(o.outcomeId()) || board.isPublicLink(o.outcomeId()));
        int risk = (top == highest ? FAVORITE_RISK : 0) + (contested ? COMMITMENT_RISK : 0);
        for (var outcome : event.outcomes()) {
            int gap = top - outcome.printedWeight();
            if (gap > 0) {
                adjustments.put(outcome.outcomeId(), -risk - Math.max(0, gap - capacity));
            }
        }
    }

    /** For an additive estimate the best sequence is the strongest distinct cards fitting the remaining slots. */
    static int capacity(ActionRound round, int references) {
        return capacity(round, references, null);
    }

    static int capacity(ActionRound round, int references, UUID spent) {
        int slots = LAST_ROUND - round.round() + (spent == null ? 1 : 0);
        return round.cards().stream()
                .map(PlayableCard::card)
                .filter(card -> !card.cardInstanceId().equals(spent))
                .distinct()
                .map(card -> strength(card, references))
                .sorted(Comparator.reverseOrder())
                .limit(Math.max(0, slots))
                .mapToInt(Integer::intValue)
                .sum();
    }

    static int strength(DealtCard card, int references) {
        // A Swing can lower only one of several tied leaders. Do not count that advantage against every leader.
        int grade = card.grade().ordinal() + 1;
        return switch (card.type()) {
            case PUSH -> 8 * grade;
            case SWING -> (references == 1 ? 14 : 9) * grade;
            default -> 0;
        };
    }

    int adjustment(PlaySpecial special) {
        if (special != null
                && special.action() == SpecialAction.REWRITE
                && special.target() instanceof Target.EventOutcome pair) {
            return adjustments.getOrDefault(pair.outcomeId(), 0);
        }
        return 0;
    }

    boolean undermines(PlayCard card, PlaySpecial special) {
        if (card == null
                || hand.get(card.cardInstanceId()).type() != CardType.SUPPRESS
                || !(card.target() instanceof Target.EventOutcome(var eventId, var outcomeId))) {
            return false;
        }
        UUID event = lockedEvent;
        if (special != null
                && special.action() == SpecialAction.REWRITE
                && special.target() instanceof Target.EventOutcome rewrite) {
            event = rewrite.eventId();
        }
        return eventId.equals(event) && openingLeaders.contains(outcomeId);
    }
}
