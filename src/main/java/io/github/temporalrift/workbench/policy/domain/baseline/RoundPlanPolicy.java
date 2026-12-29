package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import io.github.temporalrift.workbench.policy.domain.decision.BotPolicy;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyDecision;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow.ActionRound;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableCard;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial;
import io.github.temporalrift.workbench.shared.game.CardType;
import io.github.temporalrift.workbench.shared.game.SpecialAction;

/** Apply one strategy to each available slot without observing another seat's submission. */
record RoundPlanPolicy(BotPolicy strategy) implements BotPolicy {
    @Override
    public boolean supportsRoundPlans() {
        return true;
    }

    @Override
    public PolicyDecision decide(EntitledObservation observation, Set<Candidate> excluded, PolicyEntropy entropy) {
        if (!(observation.window() instanceof ActionRound round)) {
            return strategy.decide(observation, excluded, entropy);
        }
        var specials = round.specials().stream()
                .filter(s -> !s.unavailable() && inWindow(s.action(), round))
                .toList();
        var specialView = view(observation, round, List.of(), specials);
        var chosen = strategy.decide(specialView, Set.of(), entropy);
        var special = chosen instanceof PolicyDecision.Chosen(Candidate.PlaySpecial value) ? submitted(value) : null;
        var cards = round.cards().stream()
                .filter(c -> c.card().type() != CardType.STALL
                        || round.era() < 5
                                && round.round() < 3
                                && (special == null || special.action() != SpecialAction.ANNIHILATE))
                .toList();
        var cardView = view(observation, round, cards, List.of());
        var cardChoice = strategy.decide(cardView, excludedCards(excluded, special), entropy);
        var card = cardChoice instanceof PolicyDecision.Chosen(Candidate.PlayCard value) ? value : null;
        var plan = new Candidate.RoundPlan(card, special);
        if (!excluded.contains(plan)) {
            return new PolicyDecision.Chosen(plan);
        }
        var empty = new Candidate.RoundPlan(null, null);
        return excluded.contains(empty) ? new PolicyDecision.Exhausted() : new PolicyDecision.Chosen(empty);
    }

    private static Set<Candidate> excludedCards(Set<Candidate> excluded, Candidate.PlaySpecial special) {
        var refused = new HashSet<Candidate>();
        for (var candidate : excluded) {
            if (candidate instanceof Candidate.RoundPlan(var card, var ability) && Objects.equals(ability, special)) {
                refused.add(card == null ? new Candidate.Pass() : card);
            }
        }
        return refused;
    }

    private static EntitledObservation view(
            EntitledObservation observation,
            ActionRound round,
            List<PlayableCard> cards,
            List<PlayableSpecial> specials) {
        var slot = new ActionRound(round.era(), round.round(), round.hand(), cards, specials);
        return new EntitledObservation(
                observation.seatIndex(),
                observation.faction(),
                observation.events(),
                observation.otherPlayerIds(),
                slot,
                observation.board(),
                observation.rules());
    }

    private static boolean inWindow(SpecialAction action, ActionRound round) {
        return switch (action) {
            case RALLY, MOMENTUM -> false;
            case ANNIHILATE -> round.round() == 2;
            case THREAD, REWEAVE, REWRITE, FORESIGHT, FULFILLMENT -> round.round() < 3;
            case CASCADE -> round.era() < 5;
            default -> true;
        };
    }

    /** Ranking can use an outcome even when only its event is part of the command. */
    private static Candidate.PlaySpecial submitted(Candidate.PlaySpecial choice) {
        return switch (choice.action()) {
            case TAPESTRY, OBSCURE -> new Candidate.PlaySpecial(choice.action(), null);
            case FULFILLMENT ->
                new Candidate.PlaySpecial(
                        choice.action(), new Target.Events(List.of(((Target.EventOutcome) choice.target()).eventId())));
            default -> choice;
        };
    }
}
