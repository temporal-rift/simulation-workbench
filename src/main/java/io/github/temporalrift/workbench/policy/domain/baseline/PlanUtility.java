package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import io.github.temporalrift.workbench.policy.domain.decision.Candidate.Declare;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate.PlayCard;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate.PlaySpecial;
import io.github.temporalrift.workbench.policy.domain.decision.CandidateGenerator;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.Board;
import io.github.temporalrift.workbench.policy.domain.observation.DealtCard;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow.ActionRound;
import io.github.temporalrift.workbench.policy.domain.observation.DeclarationMode;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.EventView;
import io.github.temporalrift.workbench.policy.domain.observation.OutcomeView;
import io.github.temporalrift.workbench.policy.domain.port.out.DecisionTimings.Opportunity;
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
    private final int roundNumber;
    private final int highestVisible;
    private final boolean behind;
    private final FactionForecast forecast;
    private final boolean utilityThread;

    PlanUtility(EntitledObservation view) {
        this(view, null, false);
    }

    PlanUtility(EntitledObservation view, FactionForecast forecast, boolean utilityThread) {
        this.utilityThread = utilityThread;
        this.forecast = forecast;
        board = BoardReading.of(view);
        roundNumber = view.window() instanceof ActionRound window ? window.round() : 0;
        var marks = view.board().objectiveMarks();
        behind = marks != null && marks.others().stream().anyMatch(value -> value > marks.own());
        highestVisible = view.events().stream()
                .filter(event -> !event.stalled())
                .flatMap(event -> event.outcomes().stream())
                .mapToInt(BoardReading::key)
                .max()
                .orElse(0);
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
        return headroom
                + (choice.mode() == DeclarationMode.MOMENTUM ? DIRECT_SUPPORT : 0)
                + confidence(choice.outcomeId());
    }

    private int confidence(UUID id) {
        return forecast == null ? 0 : forecast.confidence(id);
    }

    static Opportunity movement(EntitledObservation view, ActionRound round) {
        var utility = new PlanUtility(view);
        if (utility.pending == null) {
            return Opportunity.NO_PENDING;
        }
        if (round.specials().stream().noneMatch(s -> s.action() == SpecialAction.REWEAVE && !s.unavailable())) {
            return Opportunity.MOVE_UNAVAILABLE;
        }
        var result = Opportunity.NO_ALTERNATIVE;
        for (var candidate : CandidateGenerator.generate(view)) {
            if (candidate instanceof PlaySpecial move
                    && move.action() == SpecialAction.REWEAVE
                    && utility.available(move)) {
                if (utility.ability(move) > 0) {
                    return Opportunity.MOVE_PREFERRED;
                }
                result = Opportunity.KEEP_PREFERRED;
            }
        }
        return result;
    }

    boolean available(PlayCard card, ActionRound round) {
        if (hand.get(card.cardInstanceId()).type() == CardType.STALL && (round.era() >= 5 || round.round() >= 3)) {
            return false;
        }
        return switch (card.target()) {
            case Target.EventOutcome pair -> !events.get(pair.eventId()).stalled();
            case Target.OutcomePair pair -> !events.get(pair.eventId()).stalled();
            case Target.Events(var ids) ->
                ids.stream().noneMatch(id -> events.get(id).stalled());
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
        if (!(special.target() instanceof Target.EventOutcome(var eventId, var outcomeId))) {
            return special.target() instanceof Target.Reservation ? 80 : 30;
        }
        var event = events.get(eventId);
        var outcome = outcomes.get(outcomeId);
        int rank = board.rank(outcomeId);
        return switch (special.action()) {
            case REWRITE -> reversal(event, outcome);
            case ANNIHILATE -> soleLeader(event, outcome) ? OBJECTIVE + rank + confidence(outcomeId) : 10;
            case FORESIGHT -> OBJECTIVE + defensibility(event, outcome) + confidence(outcomeId);
            case THREAD ->
                OBJECTIVE
                        + defensibility(event, outcome)
                        + matchBonus(event)
                        + (utilityThread ? 0 : confidence(outcomeId));
            case REWEAVE -> moveValue(event, defensibility(event, outcome) + confidence(outcomeId));
            case TAPESTRY -> OBJECTIVE;
            case SEAL -> soleLeader(event, outcome) ? DIRECT_SUPPORT + rank : -OBJECTIVE;
            case FULFILLMENT -> board.isHigh(outcomeId) ? OBJECTIVE : 20;
            case MIMIC -> 60;
            default -> 10;
        };
    }

    private int reversal(EventView event, OutcomeView outcome) {
        int gap = openingGap(event, outcome);
        // A public commitment on the runner-up risks a reversal without our own transfer.
        int shared = contested(outcome.outcomeId()) ? 45 : 0;
        long references = event.outcomes().stream()
                .filter(o -> o.printedWeight() == outcome.printedWeight() + gap)
                .count();
        int difficulty = references > 1 ? 25 : 0;
        return OBJECTIVE - 2 * gap - shared - difficulty;
    }

    private boolean contested(UUID id) {
        return board.isDeclaredByOther(id) || board.isPublicLink(id);
    }

    private int defensibility(EventView event, OutcomeView outcome) {
        var id = outcome.outcomeId();
        int rank = board.rank(id);
        if (!soleLeader(event, outcome)) {
            return rank;
        }
        // The global favorite is a predictable erasure target, even without seeing an opponent's hand.
        int exposure = roundNumber <= 2 && BoardReading.key(outcome) == highestVisible ? 65 : 0;
        return rank + 100 - exposure - (contested(id) ? 30 : 0);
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
        int gain = rank
                + matchBonus(next)
                - defensibility(current, outcomes.get(pending))
                - confidence(pending)
                - matchBonus(current);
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
        if (card.target() instanceof Target.Players(var ids, var specialSlot)) {
            int pressure = ids.stream().anyMatch(board::playedShifterLastRound) ? 15 : 0;
            return specialSlot == (roundNumber == 2) ? 45 + pressure : 25 + pressure;
        }
        var destination = switch (card.target()) {
            case Target.OutcomePair pair when dealt.type() == CardType.SWING -> pair.targetOutcomeId();
            case Target.EventOutcome pair when dealt.type() == CardType.PUSH -> pair.outcomeId();
            default -> null;
        };
        if (destination == null) {
            return indirect(dealt.type(), card.target(), special);
        }
        if (!backs(destination, special)) {
            return interference(card.target(), destination, special);
        }
        return DIRECT_SUPPORT
                + transfer(card.target(), destination)
                + dealt.grade().ordinal();
    }

    private int transfer(Target target, UUID destination) {
        if (!(target instanceof Target.OutcomePair pair)) {
            return 0;
        }
        var source = outcomes.get(pair.sourceOutcomeId());
        var goal = outcomes.get(destination);
        boolean openingLeader = openingGap(events.get(pair.eventId()), source) == 0;
        int reversalBonus = openingLeader && source.printedWeight() > goal.printedWeight() ? 20 : 0;
        return reversalBonus + board.rank(pair.sourceOutcomeId()) / 10 + 1;
    }

    private int interference(Target target, UUID destination, PlaySpecial special) {
        if (contested(destination) || board.isCommitment(destination)) {
            return -1;
        }
        if (target instanceof Target.OutcomePair pair
                && contested(pair.sourceOutcomeId())
                && !board.isCommitment(pair.sourceOutcomeId())
                && !backs(pair.sourceOutcomeId(), special)) {
            return behind ? 80 : 50;
        }
        return 0;
    }

    private int indirect(CardType type, Target target, PlaySpecial special) {
        if (type == CardType.SCAN) {
            return roundNumber < 3 ? 20 : 0;
        }
        if (type == CardType.SUPPRESS
                && target instanceof Target.EventOutcome(var eventId, var id)
                && !board.isCommitment(id)
                && !backs(id, special)) {
            if (contested(id)) {
                return behind ? 80 : 50;
            }
            boolean defending = events.get(eventId).outcomes().stream().anyMatch(o -> backs(o.outcomeId(), special));
            return defending ? 30 + board.rank(id) : 0;
        }
        if (target instanceof Target.Player(var player) && board.playedShifterLastRound(player)) {
            return switch (type) {
                case JAM, INTERCEPT, TRACE -> 25;
                default -> 0;
            };
        }
        return 0;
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
