package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import io.github.temporalrift.workbench.policy.domain.decision.Candidate.Declare;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate.PlayCard;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate.PlaySpecial;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.Board;
import io.github.temporalrift.workbench.policy.domain.observation.DealtCard;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow.ActionRound;
import io.github.temporalrift.workbench.policy.domain.observation.DeclarationMode;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.EventView;
import io.github.temporalrift.workbench.policy.domain.observation.OutcomeView;
import io.github.temporalrift.workbench.shared.game.CardType;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.game.SpecialAction;

/** Relative preferences for one observation. Values express priorities, never predicted game scores. */
final class PlanUtility {
    private static final int OBJECTIVE = 300;
    private static final int DIRECT_SUPPORT = 150;
    private final Map<UUID, EventView> events = new HashMap<>();
    private final Map<UUID, OutcomeView> outcomes = new HashMap<>();
    private final Map<UUID, DealtCard> hand;
    private final BoardReading board;
    private final boolean preview;
    private final UUID pending;

    PlanUtility(EntitledObservation view) {
        board = BoardReading.of(view);
        var chain = view.board().chain();
        pending = view.faction() == Faction.WEAVERS
                        && chain != null
                        && chain.status() == Board.ChainStatus.ACTIVE
                        && chain.pendingLink() != null
                ? chain.pendingLink().outcomeId()
                : null;
        hand = FactionRecipePolicy.cardsById(view);
        for (var event : view.events()) {
            events.put(event.eventId(), event);
            for (var outcome : event.outcomes()) {
                outcomes.put(outcome.outcomeId(), outcome);
            }
        }
        preview = view.window() instanceof ActionRound round
                && round.specials().stream()
                        .anyMatch(s -> s.action() == SpecialAction.FORESIGHT
                                && !s.unavailable()
                                && s.forecast() != null
                                && s.forecast().preview());
    }

    int campaign(Declare choice) {
        if (events.get(choice.eventId()).stalled()) {
            return -1;
        }
        // A trailing outcome leaves more headroom for personal gain.
        int headroom = 100 - outcomes.get(choice.outcomeId()).printedWeight();
        return headroom + (choice.mode() == DeclarationMode.MOMENTUM ? DIRECT_SUPPORT : 0);
    }

    boolean available(PlayCard card, ActionRound round) {
        if (hand.get(card.cardInstanceId()).type() == CardType.STALL && (round.era() >= 5 || round.round() >= 3)) {
            return false;
        }
        return switch (card.target()) {
            case Target.EventOutcome pair -> !events.get(pair.eventId()).stalled();
            case Target.OutcomePair pair -> !events.get(pair.eventId()).stalled();
            case Target.Events list ->
                list.eventIds().stream().noneMatch(id -> events.get(id).stalled());
            default -> true;
        };
    }

    boolean available(PlaySpecial special) {
        if (special.target() instanceof Target.EventOutcome pair
                && events.get(pair.eventId()).stalled()) {
            return false;
        }
        return switch (special.action()) {
            case THREAD -> pending == null;
            case REWEAVE ->
                pending != null
                        && special.target() instanceof Target.EventOutcome pair
                        && !pair.outcomeId().equals(pending);
            case TAPESTRY ->
                pending != null
                        && !board.tapestryArmed()
                        && board.confirmedLinks() >= FactionRecipePolicy.TAPESTRY_LINKS
                        && special.target() instanceof Target.EventOutcome pair
                        && pending.equals(pair.outcomeId());
            default -> !FactionRecipePolicy.wasted(special, board);
        };
    }

    PlaySpecial submitted(PlaySpecial special) {
        if (special == null) {
            return null;
        }
        if (preview
                && special.action() == SpecialAction.FORESIGHT
                && special.target() instanceof Target.EventOutcome pair) {
            return new PlaySpecial(special.action(), new Target.Preview(pair));
        }
        return RoundPlanPolicy.submitted(special);
    }

    int ability(PlaySpecial special) {
        if (special == null) {
            return 0;
        }
        if (!(special.target() instanceof Target.EventOutcome pair)) {
            return special.target() instanceof Target.Reservation ? 80 : 30;
        }
        var event = events.get(pair.eventId());
        var outcome = outcomes.get(pair.outcomeId());
        int rank = board.rank(pair.outcomeId());
        return switch (special.action()) {
            case REWRITE -> OBJECTIVE - 2 * openingGap(event, outcome);
            case ANNIHILATE -> soleLeader(event, outcome) ? OBJECTIVE + rank : 10;
            case FORESIGHT -> OBJECTIVE + rank;
            case THREAD -> OBJECTIVE + rank + matchBonus(event);
            case REWEAVE -> moveValue(event, rank);
            case TAPESTRY -> DIRECT_SUPPORT;
            case SEAL -> board.isLow(pair.outcomeId()) ? -OBJECTIVE : rank;
            case FULFILLMENT -> board.isHigh(pair.outcomeId()) ? DIRECT_SUPPORT : 20;
            case MIMIC -> 60;
            default -> 10;
        };
    }

    private static int openingGap(EventView event, OutcomeView outcome) {
        return event.outcomes().stream()
                        .mapToInt(OutcomeView::printedWeight)
                        .max()
                        .orElseThrow()
                - outcome.printedWeight();
    }

    private static boolean soleLeader(EventView event, OutcomeView outcome) {
        return outcome.knownWeight() > 0
                && event.outcomes().stream()
                        .filter(other -> !other.outcomeId().equals(outcome.outcomeId()))
                        .allMatch(other -> BoardReading.key(other) < BoardReading.key(outcome));
    }

    private static int matchBonus(EventView event) {
        return event.openingMatch() ? DIRECT_SUPPORT : 0;
    }

    private int moveValue(EventView next, int rank) {
        var current = events.get(board.eventOf(pending));
        if (current == null || current.stalled()) {
            return OBJECTIVE + rank + matchBonus(next);
        }
        int gain = rank + matchBonus(next) - board.rank(pending) - matchBonus(current);
        return gain > 0 ? OBJECTIVE + gain : -OBJECTIVE;
    }

    boolean compatible(PlayCard card, PlaySpecial special) {
        if (card == null || special == null) {
            return true;
        }
        var type = hand.get(card.cardInstanceId()).type();
        if (special.action() == SpecialAction.ANNIHILATE) {
            if (type == CardType.STALL) {
                return false;
            }
            if (special.target() instanceof Target.EventOutcome erased) {
                return !touches(card.target(), erased.outcomeId());
            }
        }
        return true;
    }

    private static boolean touches(Target target, UUID outcome) {
        return switch (target) {
            case Target.EventOutcome pair -> pair.outcomeId().equals(outcome);
            case Target.OutcomePair pair ->
                pair.sourceOutcomeId().equals(outcome) || pair.targetOutcomeId().equals(outcome);
            default -> false;
        };
    }

    int support(PlayCard card, PlaySpecial special) {
        if (card == null) {
            return 0;
        }
        var dealt = hand.get(card.cardInstanceId());
        if (card.target() instanceof Target.Players targets && targets.special()) {
            return 45;
        }
        var destination = switch (card.target()) {
            case Target.OutcomePair pair when dealt.type() == CardType.SWING -> pair.targetOutcomeId();
            case Target.EventOutcome pair when dealt.type() == CardType.PUSH -> pair.outcomeId();
            default -> null;
        };
        if (dealt.type() == CardType.SUPPRESS
                && card.target() instanceof Target.EventOutcome target
                && (board.isDeclaredByOther(target.outcomeId()) || board.isPublicLink(target.outcomeId()))
                && !board.isCommitment(target.outcomeId())) {
            return 50;
        }
        if (destination == null) {
            return dealt.type() == CardType.SCAN ? 20 : 0;
        }
        if (!backs(destination, special)) {
            return board.isDeclaredByOther(destination) || board.isPublicLink(destination) ? -1 : 0;
        }
        int donor = card.target() instanceof Target.OutcomePair pair ? board.rank(pair.sourceOutcomeId()) / 10 + 1 : 0;
        return DIRECT_SUPPORT + donor + dealt.grade().ordinal();
    }

    private boolean backs(UUID destination, PlaySpecial special) {
        if (special != null && special.target() instanceof Target.EventOutcome pair) {
            return switch (special.action()) {
                case THREAD, REWEAVE, REWRITE, FORESIGHT, MIMIC ->
                    pair.outcomeId().equals(destination);
                case SEAL -> false;
                default -> destination.equals(pending) || board.isCommitment(destination);
            };
        }
        return destination.equals(pending) || board.isCommitment(destination);
    }
}
