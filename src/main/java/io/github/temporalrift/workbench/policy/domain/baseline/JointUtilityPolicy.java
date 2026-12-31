package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import io.github.temporalrift.workbench.policy.domain.decision.BotPolicy;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate.PlayCard;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate.PlaySpecial;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate.RoundPlan;
import io.github.temporalrift.workbench.policy.domain.decision.CandidateGenerator;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyDecision;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow.ActionRound;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow.Declaration;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.game.SpecialAction;

/** Compares the value of the complete plan, keeping the generator's stable order on equal utility. */
final class JointUtilityPolicy implements BotPolicy {
    private final BotPolicy otherWindows = new FactionGreedyPolicy();

    enum Planning {
        UTILITY,
        REVERSAL,
        MONTE_CARLO,
        ERA,
        ANTICIPATION,
        UTILITY_THREAD;

        boolean anticipates() {
            return this == ANTICIPATION || this == UTILITY_THREAD;
        }
    }

    private final Planning planning;
    private final ReservationPolicy reservations;

    JointUtilityPolicy() {
        this(Planning.UTILITY);
    }

    JointUtilityPolicy(Planning planning) {
        this(planning, ReservationPolicy.FIRST_MAXIMUM);
    }

    JointUtilityPolicy(Planning planning, ReservationPolicy reservations) {
        this.planning = planning;
        this.reservations = reservations;
    }

    @Override
    public boolean supportsRoundPlans() {
        return true;
    }

    @Override
    public PolicyDecision decide(EntitledObservation view, Set<Candidate> excluded, PolicyEntropy entropy) {
        if (view.window() instanceof Declaration) {
            var utility = utility(view, entropy);
            return CandidateGenerator.generate(view).stream()
                    .filter(c -> !excluded.contains(c))
                    .max(Comparator.comparingInt(c -> c instanceof Candidate.Declare d ? utility.campaign(d) : 0))
                    .<PolicyDecision>map(PolicyDecision.Chosen::new)
                    .orElseGet(PolicyDecision.Exhausted::new);
        }
        if (!(view.window() instanceof ActionRound round)) {
            return otherWindows.decide(view, excluded, entropy);
        }
        return choosePlan(view, excluded, round, entropy);
    }

    private PolicyDecision choosePlan(
            EntitledObservation view, Set<Candidate> excluded, ActionRound round, PolicyEntropy entropy) {
        var utility = utility(view, entropy);
        var candidates = CandidateGenerator.generate(view);
        var cards = new ArrayList<PlayCard>();
        cards.add(null);
        for (var candidate : candidates) {
            if (candidate instanceof PlayCard card && utility.available(card, round)) {
                cards.add(card);
            }
        }
        var mode = view.faction() == Faction.REVISIONISTS ? planning : Planning.UTILITY;
        var planner = mode == Planning.UTILITY ? null : new ReversalPlanner(view, round);
        PlanForecast forecast = switch (mode) {
            case ERA -> new EraForecast(view, round, entropy)::bonus;
            case MONTE_CARLO, ANTICIPATION, UTILITY_THREAD -> new ReversalForecast(view, round, entropy)::bonus;
            default -> null;
        };
        var best = new BestPlan(excluded, planner, forecast);
        best.consider(cards, null, utility);
        for (var candidate : candidates) {
            if (candidate instanceof PlaySpecial special && offered(round, special) && utility.available(special)) {
                best.consider(cards, special, utility);
            }
        }
        considerForecasts(view, round, cards, utility, best);
        return best.plan == null ? new PolicyDecision.Exhausted() : new PolicyDecision.Chosen(best.plan);
    }

    private PlanUtility utility(EntitledObservation view, PolicyEntropy entropy) {
        return planning.anticipates() && FactionForecast.applies(view)
                ? new PlanUtility(view, new FactionForecast(view, entropy), planning == Planning.UTILITY_THREAD)
                : new PlanUtility(view);
    }

    private void considerForecasts(
            EntitledObservation view, ActionRound round, List<PlayCard> cards, PlanUtility utility, BestPlan best) {
        for (var offer : round.specials()) {
            if (offer.action() == SpecialAction.FORESIGHT
                    && !offer.unavailable()
                    && RoundPlanPolicy.inWindow(offer.action(), round)
                    && offer.forecast() != null
                    && !offer.forecast().preview()) {
                var forecast = offer.forecast();
                Target target = reservations.choose(view, forecast);
                if (target != null) {
                    best.consider(cards, new PlaySpecial(offer.action(), target), utility);
                }
            }
        }
    }

    private boolean offered(ActionRound round, PlaySpecial special) {
        return RoundPlanPolicy.inWindow(special.action(), round)
                && round.specials().stream()
                        .anyMatch(s -> s.action() == special.action()
                                && !s.unavailable()
                                && (s.forecast() == null
                                        || s.forecast().preview()
                                        || (reservations != ReservationPolicy.FIRST_MAXIMUM
                                                && s.forecast().write())));
    }

    private interface PlanForecast {
        int bonus(PlayCard card, PlaySpecial special);
    }

    private static final class BestPlan {
        private final Set<Candidate> excluded;
        private final ReversalPlanner planner;
        private final PlanForecast forecast;
        private RoundPlan plan;
        private int score = Integer.MIN_VALUE;

        BestPlan(Set<Candidate> excluded, ReversalPlanner planner, PlanForecast forecast) {
            this.excluded = excluded;
            this.planner = planner;
            this.forecast = forecast;
        }

        void consider(List<PlayCard> cards, PlaySpecial special, PlanUtility utility) {
            var submitted = utility.submitted(special);
            int base = utility.ability(special) + (planner == null ? 0 : planner.adjustment(special));
            for (var card : cards) {
                if (!utility.compatible(card, special) || (planner != null && planner.undermines(card, special))) {
                    continue;
                }
                int value = base + utility.support(card, special);
                if (forecast != null) {
                    value += forecast.bonus(card, special);
                }
                retain(card, submitted, value);
            }
        }

        private void retain(PlayCard card, PlaySpecial submitted, int value) {
            if (value <= score) {
                return;
            }
            var pair = new RoundPlan(card, submitted);
            if (!excluded.contains(pair)) {
                score = value;
                plan = pair;
            }
        }
    }
}
