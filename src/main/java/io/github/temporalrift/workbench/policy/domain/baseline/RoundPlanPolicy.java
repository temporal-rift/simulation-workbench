package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import io.github.temporalrift.workbench.policy.domain.decision.BotPolicy;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.CandidateGenerator;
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
                .filter(s -> directed() || s.forecast() == null || s.forecast().preview())
                .toList();
        var specialView = view(observation, round, List.of(), specials);
        var exhausted = refusedRewrites(excluded);
        var forecast = specials.stream()
                .map(PlayableSpecial::forecast)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
        while (true) {
            var preferred = preferred(specialView, forecast, exhausted);
            var decision = preferred == null
                    ? strategy.decide(specialView, exhausted, entropy)
                    : new PolicyDecision.Chosen(preferred);
            var choice = decision instanceof PolicyDecision.Chosen(var selected) ? selected : new Candidate.Pass();
            var special = submittedChoice(choice, forecast);
            var plan = chooseCard(observation, round, special, excluded, entropy);
            if (!excluded.contains(plan)) {
                return new PolicyDecision.Chosen(plan);
            }
            if (!exhausted.add(choice) || decision instanceof PolicyDecision.Exhausted) {
                break;
            }
            excludeEquivalentTargets(specialView, exhausted, choice, special);
        }
        var empty = new Candidate.RoundPlan(null, null);
        return excluded.contains(empty) ? new PolicyDecision.Exhausted() : new PolicyDecision.Chosen(empty);
    }

    // Multiple ranked outcomes can represent the same event-only or untargeted command.
    private static void excludeEquivalentTargets(
            EntitledObservation view, Set<Candidate> exhausted, Candidate choice, Candidate.PlaySpecial special) {
        if (special != null && !special.equals(choice)) {
            CandidateGenerator.generate(view).stream()
                    .filter(c ->
                            c instanceof Candidate.PlaySpecial s && submitted(s).equals(special))
                    .forEach(exhausted::add);
        }
    }

    private Candidate.PlaySpecial submittedChoice(Candidate choice, PlayableSpecial.Forecast forecast) {
        var special = choice instanceof Candidate.PlaySpecial value ? submitted(value) : null;
        if (special != null
                && special.action() == SpecialAction.FORESIGHT
                && forecast != null
                && forecast.preview()
                && special.target() instanceof Target.EventOutcome writing
                && directed()) {
            special = new Candidate.PlaySpecial(SpecialAction.FORESIGHT, new Target.Preview(writing));
        }
        return special;
    }

    private Candidate.PlaySpecial preferred(
            EntitledObservation view, PlayableSpecial.Forecast forecast, Set<Candidate> refused) {
        if (!directed()) {
            return null;
        }
        if (forecast != null && !forecast.preview()) {
            Target target = forecast.catalogEventId() == null
                    ? new Target.Preview(null)
                    : new Target.Reservation(forecast.catalogEventId(), forecast.outcomeIndex());
            var intent = new Candidate.PlaySpecial(SpecialAction.FORESIGHT, target);
            return refused.contains(intent) ? null : intent;
        }
        int threshold = strategy instanceof FactionSpreadPolicy spread
                ? spread.tapestryThreshold()
                : FactionRecipePolicy.TAPESTRY_LINKS;
        return ObjectiveTactics.ability(view, refused, threshold);
    }

    private boolean directed() {
        return strategy instanceof FactionGreedyPolicy || strategy instanceof FactionSpreadPolicy;
    }

    private Candidate.RoundPlan chooseCard(
            EntitledObservation observation,
            ActionRound round,
            Candidate.PlaySpecial special,
            Set<Candidate> excluded,
            PolicyEntropy entropy) {
        var cards = round.cards().stream()
                .filter(c -> c.card().type() != CardType.STALL
                        || round.era() < 5
                                && round.round() < 3
                                && (special == null || special.action() != SpecialAction.ANNIHILATE))
                .toList();
        var cardView = view(observation, round, cards, List.of());
        var refused = excludedCards(excluded, special);
        if (directed()) {
            var coordinated = ObjectiveTactics.support(cardView, special, refused, entropy);
            if (coordinated != null) {
                return new Candidate.RoundPlan(coordinated, special);
            }
        }
        var cardChoice = strategy.decide(cardView, refused, entropy);
        var card = cardChoice instanceof PolicyDecision.Chosen(Candidate.PlayCard value) ? value : null;
        return new Candidate.RoundPlan(card, special);
    }

    private static Set<Candidate> refusedRewrites(Set<Candidate> excluded) {
        var refused = new HashSet<Candidate>();
        for (var rejected : excluded) {
            if (rejected instanceof Candidate.RoundPlan(_, var ability)
                    && ability != null
                    && ability.action() == SpecialAction.REWRITE) {
                refused.add(ability);
            }
        }
        return refused;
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
