package io.github.temporalrift.workbench.policy.domain.baseline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.policy.PolicyFixtures;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyDecision;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.Board;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow.ActionRound;
import io.github.temporalrift.workbench.policy.domain.observation.DeclarationMode;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial.Forecast;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial.ReservationOption;
import io.github.temporalrift.workbench.policy.domain.observation.TargetShape;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.game.SpecialAction;

class ReservationPolicyTest {
    private static final List<ReservationOption> OPTIONS = List.of(
            new ReservationOption(PolicyFixtures.EVENT_A, 0, 40),
            new ReservationOption(PolicyFixtures.EVENT_A, 1, 60),
            new ReservationOption(PolicyFixtures.EVENT_B, 0, 50),
            new ReservationOption(PolicyFixtures.EVENT_B, 1, 50));
    private static final Target FAVORITE = new Target.Reservation(PolicyFixtures.EVENT_A, 1);
    private static final Target ALTERNATIVE = new Target.Reservation(PolicyFixtures.EVENT_B, 0);

    private static EntitledObservation seat(int rivals, Forecast forecast) {
        return seat(rivals, forecast, Board.EMPTY);
    }

    private static EntitledObservation seat(int rivals, Forecast forecast, Board board) {
        var offer = new PlayableSpecial(SpecialAction.FORESIGHT, TargetShape.EVENT_OUTCOME, null, forecast);
        var round = new ActionRound(1, 2, List.of(), List.of(), List.of(offer));
        return new EntitledObservation(
                0, Faction.PROPHETS, List.of(), PolicyFixtures.players().subList(0, rivals), round, board);
    }

    @Test
    void selectionUsesOnlyOfferedLeadersAndPreservesOrder() {
        var options = new ArrayList<>(OPTIONS);
        var forecast = new Forecast(false, false, false, options);
        options.clear();
        var view = seat(3, forecast);
        assertThat(ReservationPolicy.FIRST_MAXIMUM.choose(view, forecast)).isEqualTo(FAVORITE);
        assertThat(ReservationPolicy.CONSERVATIVE.choose(view, forecast)).isEqualTo(ALTERNATIVE);
        assertThat(ReservationPolicy.ADAPTIVE.choose(view, forecast)).isEqualTo(ALTERNATIVE);
        assertThat(ReservationPolicy.ADAPTIVE.choose(seat(2, forecast), forecast))
                .isEqualTo(FAVORITE);
        assertThat(ReservationPolicy.DECLINE.choose(view, forecast)).isNull();
        var only = new Forecast(false, false, false, OPTIONS.subList(0, 2));
        assertThat(ReservationPolicy.CONSERVATIVE.choose(view, only)).isNull();
        var snapshot = forecast.reservations();
        assertThatThrownBy(snapshot::clear).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void adaptiveChangesTargetOnlyWithEnoughPublicEvidence() {
        var forecast = new Forecast(false, false, false, OPTIONS);
        var declaration = new Board.PublicDeclaration(
                PolicyFixtures.players().getFirst(),
                DeclarationMode.RALLY,
                PolicyFixtures.EVENT_A,
                PolicyFixtures.A_HIGH);
        var pending = new Board.PendingLink(PolicyFixtures.EVENT_A, PolicyFixtures.A_LOW);
        var emptyChain = new Board.ChainView(Board.ChainStatus.ACTIVE, 0);
        var threshold = new Board(List.of(declaration), null, List.of(), emptyChain, List.of());
        assertThat(ReservationPolicy.ADAPTIVE.choose(seat(3, forecast, threshold), forecast))
                .isEqualTo(ALTERNATIVE);
        for (var chain : List.of(
                new Board.ChainView(Board.ChainStatus.ACTIVE, 0, pending),
                new Board.ChainView(Board.ChainStatus.ACTIVE, 1))) {
            var identified = new Board(List.of(declaration), null, List.of(), chain, List.of());
            assertThat(ReservationPolicy.ADAPTIVE.choose(seat(3, forecast, identified), forecast))
                    .isEqualTo(FAVORITE);
        }
    }

    @Test
    void preservesPreviewAndOnlyReplaysRecordedCoordinates() {
        var preview = new Forecast(false, true, false, List.of());
        var recorded = new ReservationOption(PolicyFixtures.EVENT_A, 1, null);
        var replay = new Forecast(false, false, false, List.of(recorded));
        for (var policy : ReservationPolicy.values()) {
            assertThat(policy.choose(seat(3, preview), preview)).isEqualTo(new Target.Preview(null));
            assertThat(policy.choose(seat(3, replay), replay))
                    .isEqualTo(policy == ReservationPolicy.DECLINE ? null : FAVORITE);
        }
        var incomplete = List.of(recorded, OPTIONS.getFirst());
        assertThatThrownBy(() -> new Forecast(false, false, false, incomplete))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsImpossibleReservationCoordinatesAndWeights() {
        assertThatThrownBy(() -> new ReservationOption(PolicyFixtures.EVENT_A, -1, 50))
                .isInstanceOf(IllegalArgumentException.class);
        for (int weight : List.of(-1, 101)) {
            assertThatThrownBy(() -> new ReservationOption(PolicyFixtures.EVENT_A, 0, weight))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void decliningOnlyRemovesReservationAndKeepsCardsAndWriting() {
        var source = (ActionRound) PolicyFixtures.actionRound(Faction.PROPHETS).window();
        var policy = BaselinePolicies.find("reserve-decline").orElseThrow().policy();
        for (boolean write : List.of(false, true)) {
            var forecast = new Forecast(false, false, write, OPTIONS);
            var offer = new PlayableSpecial(SpecialAction.FORESIGHT, TargetShape.EVENT_OUTCOME, null, forecast);
            var round = new ActionRound(1, 2, source.hand(), source.cards(), List.of(offer));
            var view = PolicyFixtures.observation(Faction.PROPHETS, round);
            var entropy = PolicyEntropy.derive(47, 0, round.ref(), 0);
            var decision = policy.decide(view, Set.of(), entropy);
            var plan = (Candidate.RoundPlan) ((PolicyDecision.Chosen) decision).candidate();
            assertThat(plan.card()).isNotNull();
            if (write) {
                assertThat(plan.special().action()).isEqualTo(SpecialAction.FORESIGHT);
                assertThat(plan.special().target()).isNotInstanceOf(Target.Reservation.class);
            } else {
                assertThat(plan.special()).isNull();
            }
        }
    }

    @Test
    void directedAndJointPoliciesKeepTheSameFirstMaximumAndHonorExclusions() {
        var tied = new Forecast(false, false, false, OPTIONS.subList(2, 4));
        var view = seat(3, tied);
        var plan = new Candidate.RoundPlan(null, new Candidate.PlaySpecial(SpecialAction.FORESIGHT, ALTERNATIVE));
        for (var bundle : List.of(BaselinePolicies.FACTION_GREEDY, BaselinePolicies.ANTICIPATION)) {
            var policy = bundle.policy();
            var selected = policy.decide(
                    view, Set.of(), PolicyEntropy.derive(47, 0, view.window().ref(), 0));
            assertThat(selected).isEqualTo(new PolicyDecision.Chosen(plan));
            assertThat(policy.decide(
                            view,
                            Set.of(plan),
                            PolicyEntropy.derive(47, 0, view.window().ref(), 1)))
                    .isNotEqualTo(selected);
        }
    }
}
