package io.github.temporalrift.workbench.policy.domain.baseline;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.policy.PolicyFixtures;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.CandidateGenerator;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyDecision;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow;
import io.github.temporalrift.workbench.policy.domain.observation.HandCard;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableCard;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial;
import io.github.temporalrift.workbench.policy.domain.observation.TargetShape;
import io.github.temporalrift.workbench.shared.game.CardType;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.game.SpecialAction;

class RoundPlanPolicyTest {
    private final RoundPlanPolicy policy =
            new RoundPlanPolicy((view, excluded, entropy) -> CandidateGenerator.generate(view).stream()
                    .filter(c -> !c.isFallback() && !excluded.contains(c))
                    .findFirst()
                    .<PolicyDecision>map(PolicyDecision.Chosen::new)
                    .orElseGet(PolicyDecision.Exhausted::new));

    @Test
    void retriesARefusedCardWithAnEmptySpecialSlot() {
        var card = new PlayableCard(PolicyFixtures.card(1, CardType.PUSH), TargetShape.EVENT_OUTCOME, 1);
        var round = new DecisionWindow.ActionRound(
                1, 1, List.of(new HandCard(card.card(), true)), List.of(card), List.of());
        var view = PolicyFixtures.observation(Faction.REVISIONISTS, round);
        var entropy = PolicyEntropy.derive(7, view.seatIndex(), round.ref(), 0);
        var first = (PolicyDecision.Chosen) policy.decide(view, Set.of(), entropy);
        var plan = (Candidate.RoundPlan) first.candidate();
        assertThat(plan.card()).isNotNull();
        assertThat(plan.special()).isNull();
        var retry = (PolicyDecision.Chosen) policy.decide(view, Set.of(plan), entropy);
        assertThat(retry.candidate()).isNotEqualTo(plan);
    }

    @Test
    void aRefusedRewriteIsNotRetriedWithAnotherCard() {
        var ability = new PlayableSpecial(SpecialAction.REWRITE, TargetShape.EVENT_OUTCOME);
        var card = new PlayableCard(PolicyFixtures.card(1, CardType.PUSH), TargetShape.EVENT_OUTCOME, 1);
        var round = new DecisionWindow.ActionRound(
                1, 1, List.of(new HandCard(card.card(), true)), List.of(card), List.of(ability));
        var view = PolicyFixtures.observation(Faction.REVISIONISTS, round);
        var entropy = PolicyEntropy.derive(7, view.seatIndex(), round.ref(), 0);
        var first = (PolicyDecision.Chosen) policy.decide(view, Set.of(), entropy);
        var plan = (Candidate.RoundPlan) first.candidate();
        assertThat(plan.special()).isNotNull();
        var next = (PolicyDecision.Chosen) policy.decide(view, Set.of(plan), entropy);
        var retry = (Candidate.RoundPlan) next.candidate();
        assertThat(retry.card()).isEqualTo(plan.card()).isNotNull();
        assertThat(retry.special()).isNotNull().isNotEqualTo(plan.special());
    }

    @Test
    void rejectedSpecialOnlyPlanCanChooseAnotherTarget() {
        var ability = new PlayableSpecial(SpecialAction.THREAD, TargetShape.EVENT_OUTCOME);
        var round = new DecisionWindow.ActionRound(1, 1, List.of(), List.of(), List.of(ability));
        var view = PolicyFixtures.observation(Faction.WEAVERS, round);
        var entropy = PolicyEntropy.derive(7, view.seatIndex(), round.ref(), 0);
        var first = (PolicyDecision.Chosen) policy.decide(view, Set.of(), entropy);
        var retry = (PolicyDecision.Chosen) policy.decide(view, Set.of(first.candidate()), entropy);
        var plan = (Candidate.RoundPlan) retry.candidate();
        assertThat(plan.card()).isNull();
        assertThat(plan.special()).isNotNull();
        assertThat(plan).isNotEqualTo(first.candidate());
    }

    @Test
    void choosesBothSlotsAndExcludesTheCombinationOnRetry() {
        var view = PolicyFixtures.actionRound(Faction.WEAVERS);
        var entropy = PolicyEntropy.derive(7, view.seatIndex(), view.window().ref(), 0);
        var chosen = (PolicyDecision.Chosen) policy.decide(view, Set.of(), entropy);
        var plan = (Candidate.RoundPlan) chosen.candidate();
        assertThat(plan.card()).isNotNull();
        assertThat(plan.special()).isNotNull();
        var retry = (PolicyDecision.Chosen) policy.decide(view, Set.of(plan), entropy);
        assertThat(retry.candidate()).isNotEqualTo(plan);
    }

    @Test
    void stallCannotAccompanyAnnihilateAndNeitherCanPlayInRoundThree() {
        var stall = new PlayableCard(PolicyFixtures.card(1, CardType.STALL), TargetShape.EVENT_OUTCOME, 1);
        var annihilate = new PlayableSpecial(SpecialAction.ANNIHILATE, TargetShape.EVENT_OUTCOME);
        var second = decide(2, stall, annihilate);
        assertThat(second.card()).isNull();
        assertThat(second.special().action()).isEqualTo(SpecialAction.ANNIHILATE);
        assertThat(decide(3, stall, annihilate)).isEqualTo(new Candidate.RoundPlan(null, null));
        var spent = new PlayableSpecial(SpecialAction.ANNIHILATE, TargetShape.EVENT_OUTCOME, "EXHAUSTED");
        var cardOnly = decide(2, stall, spent);
        assertThat(cardOnly.card()).isNotNull();
        assertThat(cardOnly.special()).isNull();
    }

    private Candidate.RoundPlan decide(int round, PlayableCard card, PlayableSpecial special) {
        var window = new DecisionWindow.ActionRound(
                1, round, List.of(new HandCard(card.card(), true)), List.of(card), List.of(special));
        var view = PolicyFixtures.observation(Faction.ERASERS, window);
        var entropy = PolicyEntropy.derive(7, view.seatIndex(), window.ref(), 0);
        var choice = (PolicyDecision.Chosen) policy.decide(view, Set.of(), entropy);
        return (Candidate.RoundPlan) choice.candidate();
    }
}
