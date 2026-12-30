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
    private final boolean planReversals;

    JointUtilityPolicy() {
        this(false);
    }

    JointUtilityPolicy(boolean planReversals) {
        this.planReversals = planReversals;
    }

    @Override
    public boolean supportsRoundPlans() {
        return true;
    }

    @Override
    public PolicyDecision decide(EntitledObservation view, Set<Candidate> excluded, PolicyEntropy entropy) {
        if (view.window() instanceof Declaration) {
            var utility = new PlanUtility(view);
            return CandidateGenerator.generate(view).stream()
                    .filter(c -> !excluded.contains(c))
                    .max(Comparator.comparingInt(c -> c instanceof Candidate.Declare d ? utility.campaign(d) : 0))
                    .<PolicyDecision>map(PolicyDecision.Chosen::new)
                    .orElseGet(PolicyDecision.Exhausted::new);
        }
        if (!(view.window() instanceof ActionRound round)) {
            return otherWindows.decide(view, excluded, entropy);
        }
        return choosePlan(view, excluded, round);
    }

    private PolicyDecision choosePlan(EntitledObservation view, Set<Candidate> excluded, ActionRound round) {
        var utility = new PlanUtility(view);
        var candidates = CandidateGenerator.generate(view);
        var cards = new ArrayList<PlayCard>();
        cards.add(null);
        for (var candidate : candidates) {
            if (candidate instanceof PlayCard card && utility.available(card, round)) {
                cards.add(card);
            }
        }
        var planner = planReversals && view.faction() == Faction.REVISIONISTS ? new ReversalPlanner(view, round) : null;
        var best = new BestPlan(excluded, planner);
        best.consider(cards, null, utility);
        for (var candidate : candidates) {
            if (candidate instanceof PlaySpecial special && offered(round, special) && utility.available(special)) {
                best.consider(cards, special, utility);
            }
        }
        considerForecasts(round, cards, utility, best);
        return best.plan == null ? new PolicyDecision.Exhausted() : new PolicyDecision.Chosen(best.plan);
    }

    private static void considerForecasts(ActionRound round, List<PlayCard> cards, PlanUtility utility, BestPlan best) {
        for (var offer : round.specials()) {
            if (offer.action() == SpecialAction.FORESIGHT
                    && !offer.unavailable()
                    && RoundPlanPolicy.inWindow(offer.action(), round)
                    && offer.forecast() != null
                    && !offer.forecast().preview()) {
                var forecast = offer.forecast();
                Target target = forecast.catalogEventId() == null
                        ? new Target.Preview(null)
                        : new Target.Reservation(forecast.catalogEventId(), forecast.outcomeIndex());
                best.consider(cards, new PlaySpecial(offer.action(), target), utility);
            }
        }
    }

    private static boolean offered(ActionRound round, PlaySpecial special) {
        return RoundPlanPolicy.inWindow(special.action(), round)
                && round.specials().stream()
                        .anyMatch(s -> s.action() == special.action()
                                && !s.unavailable()
                                && (s.forecast() == null || s.forecast().preview()));
    }

    private static final class BestPlan {
        private final Set<Candidate> excluded;
        private RoundPlan plan;
        private int score = Integer.MIN_VALUE;

        private final ReversalPlanner planner;

        BestPlan(Set<Candidate> excluded, ReversalPlanner planner) {
            this.excluded = excluded;
            this.planner = planner;
        }

        void consider(List<PlayCard> cards, PlaySpecial special, PlanUtility utility) {
            var submitted = utility.submitted(special);
            int base = utility.ability(special) + (planner == null ? 0 : planner.adjustment(special));
            for (var card : cards) {
                if (!utility.compatible(card, special) || (planner != null && planner.undermines(card, special))) {
                    continue;
                }
                int value = base + utility.support(card, special);
                if (value > score) {
                    var pair = new RoundPlan(card, submitted);
                    if (!excluded.contains(pair)) {
                        score = value;
                        plan = pair;
                    }
                }
            }
        }
    }
}
