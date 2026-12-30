package io.github.temporalrift.workbench.policy.domain.baseline;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import io.github.temporalrift.workbench.policy.PolicyFixtures;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyDecision;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.Band;
import io.github.temporalrift.workbench.policy.domain.observation.Board;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow;
import io.github.temporalrift.workbench.policy.domain.observation.DeclarationMode;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.EventView;
import io.github.temporalrift.workbench.policy.domain.observation.HandCard;
import io.github.temporalrift.workbench.policy.domain.observation.OutcomeView;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableCard;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial;
import io.github.temporalrift.workbench.policy.domain.observation.PublicBand;
import io.github.temporalrift.workbench.policy.domain.observation.TargetShape;
import io.github.temporalrift.workbench.policy.domain.port.out.DecisionTimings.Opportunity;
import io.github.temporalrift.workbench.shared.game.CardType;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.game.SpecialAction;
import io.github.temporalrift.workbench.shared.window.WindowKind;

class ObjectiveTacticsTest {
    static List<PolicyBundle> policies() {
        return List.of(BaselinePolicies.FACTION_GREEDY, BaselinePolicies.FACTION_UTILITY);
    }

    @Test
    void plannerAvoidsAnExposedReferenceAndReplansAfterRefusal() {
        var sheltered = new EventView(
                PolicyFixtures.EVENT_B,
                List.of(
                        new OutcomeView(PolicyFixtures.id(110), 47, null),
                        new OutcomeView(PolicyFixtures.id(111), 30, null),
                        new OutcomeView(PolicyFixtures.id(112), 23, null)));
        var events = List.of(EVENT, sheltered);
        var plan = choose(BaselinePolicies.REVERSAL, Faction.REVISIONISTS, 1, Board.EMPTY, events);
        assertThat(plan.special().target())
                .isEqualTo(new Target.EventOutcome(sheltered.eventId(), PolicyFixtures.id(111)));
        var rival = new Board.PublicDeclaration(
                PolicyFixtures.players().getFirst(),
                DeclarationMode.RALLY,
                sheltered.eventId(),
                PolicyFixtures.id(111));
        var competition = new Board(List.of(rival), null, List.of(), null, List.of());
        var alternative = choose(BaselinePolicies.REVERSAL, Faction.REVISIONISTS, 1, competition, events);
        assertThat(alternative.special().target())
                .isEqualTo(new Target.EventOutcome(EVENT.eventId(), PolicyFixtures.id(2)));
        var round = new DecisionWindow.ActionRound(
                1,
                1,
                List.of(new HandCard(SWING.card(), true)),
                List.of(SWING),
                PolicyFixtures.specialsOf(Faction.REVISIONISTS));
        var view =
                new EntitledObservation(0, Faction.REVISIONISTS, events, PolicyFixtures.players(), round, Board.EMPTY);
        assertThat(BaselinePolicies.REVERSAL
                        .policy()
                        .decide(view, Set.of(plan), PolicyEntropy.derive(7, 0, round.ref(), 1)))
                .isInstanceOfSatisfying(
                        PolicyDecision.Chosen.class,
                        next -> assertThat(next.candidate()).isNotEqualTo(plan));
    }

    @Test
    void projectionUsesEachPlayableTransferOnceAndRespectsRemainingSlotsAndTies() {
        var push = new PlayableCard(PolicyFixtures.card(2, CardType.PUSH), TargetShape.EVENT_OUTCOME, 1);
        var cards = List.of(push, SWING);
        var hand = cards.stream().map(card -> new HandCard(card.card(), true)).toList();
        var early = new DecisionWindow.ActionRound(1, 1, hand, cards, List.of());
        var late = new DecisionWindow.ActionRound(1, 3, hand, cards, List.of());
        var duplicate = new DecisionWindow.ActionRound(1, 1, hand, List.of(SWING, SWING), List.of());
        assertThat(ReversalPlanner.capacity(early, 1)).isGreaterThan(ReversalPlanner.capacity(late, 1));
        assertThat(ReversalPlanner.capacity(early, 2)).isLessThan(ReversalPlanner.capacity(early, 1));
        assertThat(ReversalPlanner.capacity(duplicate, 1)).isEqualTo(ReversalPlanner.capacity(late, 1));
    }

    @Test
    void plannerNeverSuppressesEitherLockedOpeningLeaderEvenAfterAScan() {
        var locked = new Board.OwnSubmission(
                WindowKind.ACTION_ROUND,
                1,
                null,
                null,
                SpecialAction.REWRITE,
                EVENT.eventId(),
                PolicyFixtures.A_LOW,
                null,
                List.of(),
                List.of());
        var board = Board.EMPTY.withSubmissions(List.of(locked));
        var suppress = PolicyFixtures.card(5, CardType.SUPPRESS);
        var round = new DecisionWindow.ActionRound(
                1,
                3,
                List.of(new HandCard(suppress, true)),
                List.of(new PlayableCard(suppress, TargetShape.EVENT_OUTCOME, 1)),
                List.of());
        var tied = new EventView(
                EVENT.eventId(),
                List.of(
                        new OutcomeView(PolicyFixtures.A_HIGH, 40, 25),
                        new OutcomeView(PolicyFixtures.id(2), 40, 30),
                        new OutcomeView(PolicyFixtures.A_LOW, 20, 45)));
        var view =
                new EntitledObservation(0, Faction.REVISIONISTS, List.of(tied), PolicyFixtures.players(), round, board);
        var entropy = PolicyEntropy.derive(7, 0, round.ref(), 0);
        assertThat(BaselinePolicies.REVERSAL.policy().decide(view, Set.of(), entropy))
                .isEqualTo(new PolicyDecision.Chosen(new Candidate.RoundPlan(null, null)));
    }

    @Test
    void plannerLeavesOtherFactionsOnUtility() {
        for (var view : PinnedDecisions.corpus()) {
            if (view.faction() != Faction.REVISIONISTS) {
                var ref = view.window().ref();
                assertThat(BaselinePolicies.REVERSAL
                                .policy()
                                .decide(view, Set.of(), PolicyEntropy.derive(7, 0, ref, 0)))
                        .isEqualTo(BaselinePolicies.FACTION_UTILITY
                                .policy()
                                .decide(view, Set.of(), PolicyEntropy.derive(7, 0, ref, 0)));
            }
        }
    }

    @Test
    void specialistKeepsItsFactionAssignmentAcrossWindows() {
        for (var faction : Faction.values()) {
            var expected = faction == Faction.PROPHETS || faction == Faction.WEAVERS
                    ? BaselinePolicies.FACTION_SPREAD
                    : BaselinePolicies.FACTION_UTILITY;
            for (var view : PolicyFixtures.allWindows(faction)) {
                var ref = view.window().ref();
                assertThat(BaselinePolicies.SPECIALIST
                                .policy()
                                .decide(view, Set.of(), PolicyEntropy.derive(7, 0, ref, 0)))
                        .isEqualTo(expected.policy().decide(view, Set.of(), PolicyEntropy.derive(7, 0, ref, 0)));
            }
        }
    }

    @Test
    void prophetProtectsALeadingWritingAndAvoidsSuppressingIt() {
        var writing = new Board.OwnSubmission(
                WindowKind.ACTION_ROUND,
                1,
                null,
                null,
                SpecialAction.FORESIGHT,
                EVENT.eventId(),
                PolicyFixtures.A_HIGH,
                null,
                List.of(),
                List.of());
        var board = Board.EMPTY.withSubmissions(List.of(writing));
        var card = PolicyFixtures.card(7, CardType.SUPPRESS);
        var round = new DecisionWindow.ActionRound(
                1,
                2,
                List.of(new HandCard(card, true)),
                List.of(new PlayableCard(card, TargetShape.EVENT_OUTCOME, 1)),
                List.of(new PlayableSpecial(SpecialAction.SEAL, TargetShape.EVENT_OUTCOME)));
        var view = new EntitledObservation(0, Faction.PROPHETS, List.of(EVENT), PolicyFixtures.players(), round, board);
        var utility = new PlanUtility(view);
        var leader = new Target.EventOutcome(EVENT.eventId(), PolicyFixtures.A_HIGH);
        var runnerUp = new Target.EventOutcome(EVENT.eventId(), PolicyFixtures.id(2));
        var seal = new Candidate.PlaySpecial(SpecialAction.SEAL, leader);
        assertThat(utility.ability(seal)).isPositive();
        assertThat(utility.ability(new Candidate.PlaySpecial(SpecialAction.SEAL, runnerUp)))
                .isNegative();
        assertThat(utility.support(new Candidate.PlayCard(card.cardInstanceId(), leader), seal))
                .isZero();
        assertThat(utility.support(new Candidate.PlayCard(card.cardInstanceId(), runnerUp), null))
                .isPositive();
    }

    @Test
    void interferingWithARivalIsMoreUrgentWhenTrailing() {
        var rival = new Board.PublicDeclaration(
                PolicyFixtures.players().getFirst(), DeclarationMode.RALLY, EVENT.eventId(), PolicyFixtures.A_HIGH);
        var board = new Board(List.of(rival), null, List.of(), null, List.of());
        var behind = new Board(
                List.of(rival),
                null,
                List.of(),
                null,
                List.of(),
                List.of(),
                null,
                new Board.ObjectiveMarks(0, List.of(1)));
        var round = new DecisionWindow.ActionRound(
                1, 2, List.of(new HandCard(SWING.card(), true)), List.of(SWING), List.of());
        var view =
                new EntitledObservation(0, Faction.ACTIVISTS, List.of(EVENT), PolicyFixtures.players(), round, board);
        var swing = new Candidate.PlayCard(
                SWING.card().cardInstanceId(),
                new Target.OutcomePair(EVENT.eventId(), PolicyFixtures.A_HIGH, PolicyFixtures.A_LOW));
        int pressure = new PlanUtility(view).support(swing, null);
        assertThat(pressure).isPositive();
        assertThat(new PlanUtility(view.withBoard(behind)).support(swing, null)).isGreaterThan(pressure);
    }

    @Test
    void movementRequiresAnOfferedActionAndADistinctLiveDestination() {
        var round =
                new DecisionWindow.ActionRound(1, 2, List.of(), List.of(), PolicyFixtures.specialsOf(Faction.WEAVERS));
        var view = new EntitledObservation(0, Faction.WEAVERS, List.of(EVENT), List.of(), round, Board.EMPTY);
        assertThat(BaselinePolicies.movement(view, round)).isEqualTo(Opportunity.NO_PENDING);
        var link = new Board.PendingLink(EVENT.eventId(), PolicyFixtures.A_HIGH);
        var chain = new Board.ChainView(Board.ChainStatus.ACTIVE, 1, link);
        var board = new Board(List.of(), null, List.of(), chain, List.of());
        var unavailable = new DecisionWindow.ActionRound(1, 2, List.of(), List.of(), List.of());
        var waiting = new EntitledObservation(0, Faction.WEAVERS, List.of(EVENT), List.of(), unavailable, board);
        assertThat(BaselinePolicies.movement(waiting, unavailable)).isEqualTo(Opportunity.MOVE_UNAVAILABLE);
        var stalled = new EventView(EVENT.eventId(), EVENT.outcomes(), true, false);
        var blocked = new EntitledObservation(0, Faction.WEAVERS, List.of(stalled), List.of(), round, board);
        assertThat(BaselinePolicies.movement(blocked, round)).isEqualTo(Opportunity.NO_ALTERNATIVE);
    }

    @Test
    void utilityChoosesTheCloserReversalAndReplansAfterARefusal() {
        var close = new EventView(
                PolicyFixtures.EVENT_B,
                List.of(
                        new OutcomeView(PolicyFixtures.id(110), 43, null),
                        new OutcomeView(PolicyFixtures.id(111), 32, null),
                        new OutcomeView(PolicyFixtures.id(112), 25, null)));
        var round = new DecisionWindow.ActionRound(
                1,
                1,
                List.of(new HandCard(SWING.card(), true)),
                List.of(SWING),
                PolicyFixtures.specialsOf(Faction.REVISIONISTS));
        var view = new EntitledObservation(
                0, Faction.REVISIONISTS, List.of(EVENT, close), PolicyFixtures.players(), round, Board.EMPTY);
        var policy = BaselinePolicies.FACTION_UTILITY.policy();
        var entropy = PolicyEntropy.derive(7, 0, round.ref(), 0);
        var first = (Candidate.RoundPlan) ((PolicyDecision.Chosen) policy.decide(view, Set.of(), entropy)).candidate();
        assertThat(first.special().target())
                .isEqualTo(new Target.EventOutcome(close.eventId(), PolicyFixtures.id(111)));
        assertThat(first.card().target())
                .isEqualTo(new Target.OutcomePair(close.eventId(), PolicyFixtures.id(110), PolicyFixtures.id(111)));
        assertThat(policy.decide(view, Set.of(first), entropy))
                .isInstanceOfSatisfying(
                        PolicyDecision.Chosen.class,
                        next -> assertThat(next.candidate()).isNotEqualTo(first));
        var declaration = new Board.PublicDeclaration(
                PolicyFixtures.players().getFirst(), DeclarationMode.RALLY, close.eventId(), PolicyFixtures.id(111));
        var board = new Board(List.of(declaration), null, List.of(), null, List.of());
        var alternative = choose(BaselinePolicies.FACTION_UTILITY, Faction.REVISIONISTS, 1, board, view.events());
        assertThat(alternative.special().target())
                .isEqualTo(new Target.EventOutcome(EVENT.eventId(), PolicyFixtures.id(2)));
        var writing = choose(BaselinePolicies.FACTION_UTILITY, Faction.PROPHETS, 1, Board.EMPTY, view.events());
        assertThat(writing.special().target())
                .isEqualTo(new Target.EventOutcome(close.eventId(), PolicyFixtures.id(110)));
    }

    private static final EventView EVENT = new EventView(
            PolicyFixtures.EVENT_A,
            List.of(
                    new OutcomeView(PolicyFixtures.A_HIGH, 50, null),
                    new OutcomeView(PolicyFixtures.id(2), 35, null),
                    new OutcomeView(PolicyFixtures.A_LOW, 15, null)));
    private static final PlayableCard SWING =
            new PlayableCard(PolicyFixtures.card(1, CardType.SWING), TargetShape.OUTCOME_PAIR, 1);

    @ParameterizedTest
    @MethodSource("policies")
    void reversalTakesWeightFromTheOpeningLeader(PolicyBundle policy) {
        var choice = choose(policy, Faction.REVISIONISTS, 1, Board.EMPTY, List.of(EVENT));
        assertThat(choice.special().target()).isEqualTo(new Target.EventOutcome(EVENT.eventId(), PolicyFixtures.id(2)));
        assertThat(choice.card().target())
                .isEqualTo(new Target.OutcomePair(EVENT.eventId(), PolicyFixtures.A_HIGH, PolicyFixtures.id(2)));
    }

    @ParameterizedTest
    @MethodSource("policies")
    void prophetBacksTheWriting(PolicyBundle policy) {
        var choice = choose(policy, Faction.PROPHETS, 1, Board.EMPTY, List.of(EVENT));
        assertThat(choice.special().action()).isEqualTo(SpecialAction.FORESIGHT);
        assertThat(((Target.OutcomePair) choice.card().target()).targetOutcomeId())
                .isEqualTo(PolicyFixtures.A_HIGH);
    }

    @ParameterizedTest
    @MethodSource("policies")
    void activistBacksOwnDeclarationEvenWhenBehind(PolicyBundle policy) {
        var declaration = new Board.PublicDeclaration(
                PolicyFixtures.id(91), DeclarationMode.RALLY, EVENT.eventId(), PolicyFixtures.A_LOW);
        var board = new Board(List.of(declaration), null, List.of(), null, List.of());
        var choice = choose(policy, Faction.ACTIVISTS, 1, board, List.of(EVENT));
        assertThat(((Target.OutcomePair) choice.card().target()).targetOutcomeId())
                .isEqualTo(PolicyFixtures.A_LOW);
    }

    @ParameterizedTest
    @MethodSource("policies")
    void eraserRemovesSoleLeaderInSecondRound(PolicyBundle policy) {
        var choice = choose(policy, Faction.ERASERS, 2, Board.EMPTY, List.of(EVENT));
        assertThat(choice.special())
                .isEqualTo(new Candidate.PlaySpecial(
                        SpecialAction.ANNIHILATE, new Target.EventOutcome(EVENT.eventId(), PolicyFixtures.A_HIGH)));
    }

    @ParameterizedTest
    @MethodSource("policies")
    void weaverMovesToAMatchBeforeBandsAndGuardsAnEstablishedLink(PolicyBundle bundle) {
        var match = new EventView(
                PolicyFixtures.EVENT_B, PolicyFixtures.events().get(1).outcomes(), false, true);
        var events = List.of(EVENT, match);
        var choice = choose(bundle, Faction.WEAVERS, 1, Board.EMPTY, events);
        assertThat(((Target.EventOutcome) choice.special().target()).eventId()).isEqualTo(match.eventId());
        var pending = new Board.PendingLink(EVENT.eventId(), PolicyFixtures.A_HIGH);
        var chain = new Board.ChainView(Board.ChainStatus.ACTIVE, 2, pending);
        var board = new Board(List.of(), null, List.of(), chain, List.of());
        assertThat(choose(bundle, Faction.WEAVERS, 2, board, events).special().action())
                .isEqualTo(SpecialAction.REWEAVE);
        assertThat(choose(bundle, Faction.WEAVERS, 2, board, List.of(EVENT))
                        .special()
                        .action())
                .isEqualTo(SpecialAction.TAPESTRY);
    }

    @Test
    void scopedThresholdDelaysProtectionAndVisibleRiskAllowsMovement() {
        var pending = new Board.PendingLink(EVENT.eventId(), PolicyFixtures.A_HIGH);
        var chain = new Board.ChainView(Board.ChainStatus.ACTIVE, 2, pending);
        var board = new Board(List.of(), null, List.of(), chain, List.of());
        var round =
                new DecisionWindow.ActionRound(2, 2, List.of(), List.of(), PolicyFixtures.specialsOf(Faction.WEAVERS));
        var view = new EntitledObservation(0, Faction.WEAVERS, List.of(EVENT), List.of(), round, board);
        assertThat(BaselinePolicies.movement(view, round)).isEqualTo(Opportunity.KEEP_PREFERRED);
        var key = SearchParameters.scoped(SearchParameters.TAPESTRY_LINKS, Faction.WEAVERS);
        var policy = new FactionSpreadPolicy(SearchParameters.of(Map.of(key, 4)));
        assertThat(ObjectiveTactics.ability(view, Set.of(), policy.tapestryThreshold()))
                .isNull();
        var changed = new EventView(
                EVENT.eventId(),
                List.of(
                        new OutcomeView(PolicyFixtures.A_HIGH, 50, null, new PublicBand(Band.LOW, 2)),
                        new OutcomeView(PolicyFixtures.A_LOW, 35, null, new PublicBand(Band.HIGH, 2))));
        assertThat(choose(Faction.WEAVERS, 2, board, List.of(changed)).special().action())
                .isEqualTo(SpecialAction.REWEAVE);
        var risk = new EntitledObservation(0, Faction.WEAVERS, List.of(changed), List.of(), round, board);
        assertThat(BaselinePolicies.movement(risk, round)).isEqualTo(Opportunity.MOVE_PREFERRED);
    }

    private static Candidate.RoundPlan choose(Faction faction, int number, Board board, List<EventView> events) {
        return choose(BaselinePolicies.FACTION_GREEDY, faction, number, board, events);
    }

    private static Candidate.RoundPlan choose(
            PolicyBundle policy, Faction faction, int number, Board board, List<EventView> events) {
        var round = new DecisionWindow.ActionRound(
                1,
                number,
                List.of(new HandCard(SWING.card(), true)),
                List.of(SWING),
                PolicyFixtures.specialsOf(faction));
        var view = new EntitledObservation(0, faction, events, PolicyFixtures.players(), round, board);
        var decision = policy.policy().decide(view, Set.of(), PolicyEntropy.derive(7, 0, round.ref(), 0));
        return (Candidate.RoundPlan) ((PolicyDecision.Chosen) decision).candidate();
    }
}
