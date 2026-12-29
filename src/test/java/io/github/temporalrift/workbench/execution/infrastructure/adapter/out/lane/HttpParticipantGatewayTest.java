package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

import io.github.temporalrift.workbench.execution.domain.run.WindowClosedException;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.ActionApi;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.ActionType;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.HandSelectionRequest;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.ParadoxResolutionCardRequest;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.SubmitRoundPlanRequest;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.SubmitRoundPlanResponse;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.ProjectionApi;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.ActivistDeclarationMode;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.CardGrade;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.CardType;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.EligibleResolutionCard;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.Phase;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.PhaseContext;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.PlayerGameStateResponse;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.Reconciliation;
import io.github.temporalrift.workbench.policy.domain.decision.SubmissionOutcome;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow;
import io.github.temporalrift.workbench.policy.domain.observation.DeclarationMode;
import io.github.temporalrift.workbench.shared.game.SpecialAction;

class HttpParticipantGatewayTest {

    private static final UUID EVENT = ProjectionStates.EVENT;
    private static final UUID HIGH = ProjectionStates.OUTCOME_HIGH;

    private final ProjectionApi projection = mock(ProjectionApi.class);
    private final ActionApi action = mock(ActionApi.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AtomicBoolean settled = new AtomicBoolean(true);
    private HttpParticipantGateway gateway;

    @BeforeEach
    void setUp() {
        gateway = new HttpParticipantGateway(
                ProjectionStates.GAME,
                List.of(new HttpParticipantGateway.Participant(1, ProjectionStates.ME, projection, action)),
                settled::get,
                new LaneWaits(registry));
    }

    @Test
    void observesTheSeatsOwnWindowThroughItsOwnProjectionClient() {
        state(ProjectionStates.handSelection(1));

        var observation = gateway.observe(1);

        assertThat(observation.window()).isInstanceOf(DecisionWindow.HandSelection.class);
        verify(projection).getGameState(ProjectionStates.GAME);
    }

    @Test
    void aWindowThatClosedBeforeObservationIsReportedAsClosed() {
        state(ProjectionStates.base(Phase.RESOLUTION, 1));

        assertThatThrownBy(() -> gateway.observe(1)).isInstanceOf(WindowClosedException.class);
    }

    @Test
    void anEndedGameIsObservedAsTerminalReadinessAndConfirmedWithoutAnyCall() {
        state(ProjectionStates.base(Phase.GAME_ENDED, 5));

        var observation = gateway.observe(1);

        assertThat(observation.window()).isEqualTo(new DecisionWindow.TerminalReadiness(5));
        assertThat(gateway.submit(1, new Candidate.ConfirmReady())).isInstanceOf(SubmissionOutcome.Accepted.class);
        assertThat(gateway.reconcile(1)).isEqualTo(new Reconciliation.Accepted(new Candidate.ConfirmReady()));
        verifyNoInteractions(action);
    }

    @Test
    void submittingWithoutAnObservedWindowIsRefused() {
        var pass = new Candidate.Pass();
        assertThatThrownBy(() -> gateway.submit(1, pass)).isInstanceOf(WindowClosedException.class);
    }

    @Test
    void everyCommandSentAddsOneAcknowledgementWaitAndTerminalReadinessAddsNone() {
        state(ProjectionStates.handSelection(2));
        gateway.observe(1);
        var kept = List.of(new UUID(0, 100), new UUID(0, 101), new UUID(0, 102), new UUID(0, 103), new UUID(0, 104));

        gateway.submit(1, new Candidate.KeepHand(kept));
        gateway.submit(1, new Candidate.KeepHand(kept));
        state(ProjectionStates.base(Phase.GAME_ENDED, 5));
        gateway.observe(1);
        gateway.submit(1, new Candidate.ConfirmReady());

        assertThat(registry.get("workbench.lane.wait")
                        .tag("kind", "ACKNOWLEDGEMENT")
                        .timer()
                        .count())
                .isEqualTo(2);
    }

    @Test
    void aSixCardSelectionUsesTheNinthSlotAndRejectsAnUndersizedSelection() {
        state(ProjectionStates.handSelection(2, 9, 6));
        gateway.observe(1);
        var kept = java.util.stream.LongStream.rangeClosed(103, 108)
                .mapToObj(ProjectionStates::id)
                .toList();
        var undersized = new Candidate.KeepHand(kept.subList(0, 5));
        assertThatThrownBy(() -> gateway.submit(1, undersized)).hasMessageContaining("private deal");
        org.mockito.Mockito.verifyNoInteractions(action);
        gateway.submit(1, new Candidate.KeepHand(kept));
        var request = ArgumentCaptor.forClass(HandSelectionRequest.class);
        verify(action).selectHand(eq(ProjectionStates.GAME), eq(2), request.capture());
        assertThat(request.getValue().getKeptCardInstanceIds()).containsExactlyInAnyOrderElementsOf(kept);
    }

    @Test
    void handSelectionPostsExactlyTheKeptCardsToTheObservedEra() {
        state(ProjectionStates.handSelection(2));
        gateway.observe(1);
        var kept = List.of(new UUID(0, 100), new UUID(0, 101), new UUID(0, 102), new UUID(0, 103), new UUID(0, 104));

        var outcome = gateway.submit(1, new Candidate.KeepHand(kept));

        assertThat(outcome).isInstanceOf(SubmissionOutcome.Accepted.class);
        var request = ArgumentCaptor.forClass(HandSelectionRequest.class);
        verify(action).selectHand(eq(ProjectionStates.GAME), eq(2), request.capture());
        assertThat(request.getValue().getKeptCardInstanceIds()).containsExactlyInAnyOrderElementsOf(kept);
    }

    @Test
    void bothSlotsShareOneStableRequestAndOnlyItsPrivateReceiptRecoversTheChoice() {
        var state = ProjectionStates.actionRound(2, 1, List.of());
        state(state);
        gateway.observe(1);
        var otherEvent = UUID.randomUUID();
        var plan = new Candidate.RoundPlan(
                new Candidate.PlayCard(UUID.randomUUID(), new Target.EventOutcome(EVENT, HIGH)),
                new Candidate.PlaySpecial(
                        SpecialAction.REWEAVE, new Target.EventOutcome(otherEvent, UUID.randomUUID())));
        when(action.submitRoundPlan(any(), any(), any(), any())).thenThrow(new ResourceAccessException("lost"));

        assertThat(gateway.submit(1, plan)).isInstanceOf(SubmissionOutcome.Unacknowledged.class);
        assertThat(gateway.reconcile(1)).isInstanceOf(Reconciliation.NotAccepted.class);
        assertThat(gateway.submit(1, plan)).isInstanceOf(SubmissionOutcome.Unacknowledged.class);
        var sent = ArgumentCaptor.forClass(SubmitRoundPlanRequest.class);
        verify(action, times(2)).submitRoundPlan(eq(ProjectionStates.GAME), eq(2), eq(1), sent.capture());
        var request = sent.getValue();
        assertThat(sent.getAllValues()).containsOnly(request);
        assertThat(request.getCard().getTargetEventId()).isEqualTo(EVENT);
        assertThat(request.getSpecial().getTargetEventId()).isEqualTo(otherEvent);
        state.setReadyPlayerIds(Set.of(ProjectionStates.ME));
        assertThat(gateway.reconcile(1)).isInstanceOf(Reconciliation.Pending.class);
        state.getMyRoundPlan().setPlanId(UUID.randomUUID());
        assertThat(gateway.reconcile(1)).isInstanceOf(Reconciliation.Pending.class);
        state.getMyRoundPlan().setPlanId(request.getPlanId());
        state.setRoundNumber(2);
        assertThat(gateway.reconcile(1)).isInstanceOf(Reconciliation.Pending.class);
        state.setRoundNumber(1);
        assertThat(gateway.reconcile(1)).isEqualTo(new Reconciliation.Accepted(plan));
    }

    @Test
    void anEmptyRoundStillRequiresAMatchingLockedReceipt() {
        state(ProjectionStates.actionRound(1, 3, List.of()));
        gateway.observe(1);
        var plan = new Candidate.RoundPlan(null, null);
        when(action.submitRoundPlan(any(), any(), any(), any())).thenAnswer(call -> {
            SubmitRoundPlanRequest request = call.getArgument(3);
            assertThat(request.getCard()).isNull();
            assertThat(request.getSpecial()).isNull();
            return ResponseEntity.ok(
                    new SubmitRoundPlanResponse(request.getPlanId(), SubmitRoundPlanResponse.StatusEnum.LOCKED));
        });
        assertThat(gateway.submit(1, plan)).isInstanceOf(SubmissionOutcome.Accepted.class);
        doReturn(ResponseEntity.ok(
                        new SubmitRoundPlanResponse(UUID.randomUUID(), SubmitRoundPlanResponse.StatusEnum.LOCKED)))
                .when(action)
                .submitRoundPlan(any(), any(), any(), any());
        assertThat(gateway.submit(1, plan)).isInstanceOf(SubmissionOutcome.Unacknowledged.class);
    }

    @Test
    void individualActionsFailWithoutContactingTheGameService() {
        state(ProjectionStates.actionRound(1, 1, List.of()));
        gateway.observe(1);
        var pass = new Candidate.Pass();
        assertThatThrownBy(() -> gateway.submit(1, pass)).hasMessageContaining("two-slot plan");
        org.mockito.Mockito.verifyNoInteractions(action);
    }

    @Test
    void declarationsAndParadoxResolutionUseTheirOwnOperations() {
        var declaration = ProjectionStates.base(Phase.ERA_START, 2);
        declaration.setPhaseContext(new PhaseContext(true, false));
        declaration.setMyEligibleDeclarationModes(Set.of(ActivistDeclarationMode.RALLY));
        state(declaration);
        gateway.observe(1);

        gateway.submit(1, new Candidate.Declare(DeclarationMode.RALLY, EVENT, HIGH));
        gateway.submit(1, new Candidate.Decline());

        verify(action).recordActivistDeclaration(eq(ProjectionStates.GAME), eq(2), any());
        verify(action).declineDeclaration(ProjectionStates.GAME, 2);

        var paradox = ProjectionStates.base(Phase.PARADOX_RESOLUTION, 4);
        paradox.setPhaseContext(new PhaseContext(false, true));
        paradox.setMyEligibleResolutionCards(
                List.of(new EligibleResolutionCard(new UUID(0, 9), CardType.STABILIZE, CardGrade.II)));
        state(paradox);
        gateway.observe(1);

        gateway.submit(1, new Candidate.PlayParadoxCard(new UUID(0, 9), new Target.EventOutcome(EVENT, HIGH)));
        gateway.submit(1, new Candidate.PassParadox());

        var request = ArgumentCaptor.forClass(ParadoxResolutionCardRequest.class);
        verify(action, times(2)).submitParadoxResolutionCard(eq(ProjectionStates.GAME), eq(4), request.capture());
        assertThat(request.getAllValues().get(0).getActionType()).isEqualTo(ActionType.CARD);
        assertThat(request.getAllValues().get(0).getCardInstanceId()).isEqualTo(new UUID(0, 9));
        assertThat(request.getAllValues().get(0).getTargetEventId()).isEqualTo(EVENT);
        assertThat(request.getAllValues().get(1).getActionType()).isEqualTo(ActionType.PASS);
        assertThat(request.getAllValues().get(1).getCardInstanceId()).isNull();
    }

    @Test
    void aDefiniteRejectionCarriesTheServicesProblemCode() {
        state(ProjectionStates.handSelection(1));
        gateway.observe(1);
        when(action.selectHand(any(), any(), any()))
                .thenThrow(
                        problem(HttpStatus.UNPROCESSABLE_CONTENT, "{\"code\":\"422-03\",\"detail\":\"bad target\"}"));

        var outcome = gateway.submit(
                1,
                new Candidate.KeepHand(List.of(
                        new UUID(0, 100), new UUID(0, 101), new UUID(0, 102), new UUID(0, 103), new UUID(0, 104))));

        assertThat(outcome).isEqualTo(new SubmissionOutcome.Rejected("422-03"));
    }

    @Test
    void aRejectionWithoutABodyFallsBackToTheHttpStatus() {
        state(ProjectionStates.handSelection(1));
        gateway.observe(1);
        when(action.selectHand(any(), any(), any())).thenThrow(problem(HttpStatus.CONFLICT, ""));

        assertThat(gateway.submit(
                        1,
                        new Candidate.KeepHand(List.of(
                                new UUID(0, 100),
                                new UUID(0, 101),
                                new UUID(0, 102),
                                new UUID(0, 103),
                                new UUID(0, 104)))))
                .isEqualTo(new SubmissionOutcome.Rejected("409"));
    }

    @Test
    void aLostResponseAndAServerErrorLeaveTheOutcomeUnknown() {
        state(ProjectionStates.handSelection(1));
        gateway.observe(1);
        when(action.selectHand(any(), any(), any()))
                .thenThrow(new ResourceAccessException("connection reset"))
                .thenThrow(HttpServerErrorException.create(
                        HttpStatus.BAD_GATEWAY, "", new HttpHeaders(), new byte[0], StandardCharsets.UTF_8));

        assertThat(gateway.submit(
                        1,
                        new Candidate.KeepHand(List.of(
                                new UUID(0, 100),
                                new UUID(0, 101),
                                new UUID(0, 102),
                                new UUID(0, 103),
                                new UUID(0, 104)))))
                .isInstanceOf(SubmissionOutcome.Unacknowledged.class);
        assertThat(gateway.submit(
                        1,
                        new Candidate.KeepHand(List.of(
                                new UUID(0, 100),
                                new UUID(0, 101),
                                new UUID(0, 102),
                                new UUID(0, 103),
                                new UUID(0, 104)))))
                .isInstanceOf(SubmissionOutcome.Unacknowledged.class);
    }

    @Test
    void reconciliationIsPendingUntilTheGameHasSettled() {
        state(ProjectionStates.actionRound(1, 1, List.of()));
        gateway.observe(1);
        settled.set(false);

        assertThat(gateway.reconcile(1)).isInstanceOf(Reconciliation.Pending.class);
    }

    @Test
    void reconciliationConcludesNotAcceptedOnlyFromCurrentState() {
        state(ProjectionStates.actionRound(1, 1, List.of()));
        gateway.observe(1);

        assertThat(gateway.reconcile(1)).isInstanceOf(Reconciliation.NotAccepted.class);
    }

    @Test
    void anUnreadableStateFailsTheAttemptInsteadOfGuessing() {
        when(projection.getGameState(any())).thenThrow(new ResourceAccessException("down"));

        assertThatThrownBy(() -> gateway.observe(1)).hasMessageContaining("could not be read");
        org.mockito.Mockito.verifyNoInteractions(action);
    }

    @Test
    void aProjectionThatDoesNotHoldTheGameYetIsNotAFailure() {
        when(projection.getGameState(any()))
                .thenThrow(
                        HttpClientErrorException.create(HttpStatus.NOT_FOUND, "", new HttpHeaders(), new byte[0], null))
                .thenThrow(HttpServerErrorException.create(
                        HttpStatus.SERVICE_UNAVAILABLE, "", new HttpHeaders(), new byte[0], null))
                .thenReturn(ResponseEntity.ok(ProjectionStates.base(Phase.HAND_SELECTION, 1)));

        assertThat(gateway.stateOnceProjected(1)).isEmpty();
        assertThat(gateway.stateOnceProjected(1)).isEmpty();
        assertThat(gateway.stateOnceProjected(1)).isPresent();
    }

    @Test
    void aProjectionThatFailsForAnotherReasonIsStillAFailure() {
        when(projection.getGameState(any()))
                .thenThrow(HttpServerErrorException.create(
                        HttpStatus.INTERNAL_SERVER_ERROR, "", new HttpHeaders(), new byte[0], null));

        assertThatThrownBy(() -> gateway.stateOnceProjected(1)).hasMessageContaining("could not be read");
    }

    private void state(PlayerGameStateResponse state) {
        when(projection.getGameState(ProjectionStates.GAME)).thenReturn(ResponseEntity.ok(state));
    }

    private static HttpClientErrorException problem(HttpStatus status, String body) {
        return HttpClientErrorException.create(
                status,
                status.getReasonPhrase(),
                new HttpHeaders(),
                body.getBytes(StandardCharsets.UTF_8),
                StandardCharsets.UTF_8);
    }
}
