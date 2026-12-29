package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import io.github.temporalrift.workbench.execution.domain.run.AttemptFailedException;
import io.github.temporalrift.workbench.execution.domain.run.WindowClosedException;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.ActionApi;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.ActionType;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.ActivistDeclarationMode;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.ActivistDeclarationRequest;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.HandSelectionRequest;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.ParadoxResolutionCardRequest;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.SubmitRoundPlanResponse;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.ProjectionApi;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.Phase;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.PlayerGameStateResponse;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.Reconciliation;
import io.github.temporalrift.workbench.policy.domain.decision.SubmissionOutcome;
import io.github.temporalrift.workbench.policy.domain.observation.DealtCard;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.TableRules;
import io.github.temporalrift.workbench.policy.domain.port.out.ParticipantGateway;
import io.github.temporalrift.workbench.shared.execution.FailureCode;

/**
 * The participant operations of one game over the generated clients. Every call is made as the seat's own
 * authenticated bot, and every observation is built from that bot's own projection response. Execution
 * control is never reachable from here.
 */
public class HttpParticipantGateway implements ParticipantGateway {

    private final UUID gameId;
    private final BiConsumer<Participant, PlayerGameStateResponse> terminal;
    private final Set<Integer> reported = ConcurrentHashMap.newKeySet();
    private final TableRules tableRules;
    private final Map<Integer, Participant> participants;
    private final BooleanSupplier settled;
    private final LaneWaits waits;
    private final Map<Integer, ObservationMapper.Owed> open = new ConcurrentHashMap<>();

    private record SentPlan(UUID id, Candidate.RoundPlan choice) {}

    private final Map<Integer, SentPlan> plans = new ConcurrentHashMap<>();
    private final Set<Integer> ready = ConcurrentHashMap.newKeySet();

    /** One seat's bot identity and its clients. */
    public record Participant(int seatIndex, UUID playerId, ProjectionApi projection, ActionApi action) {}

    /**
     * @param settled whether the services and projection have settled, so accepted state is current
     */
    public HttpParticipantGateway(UUID gameId, List<Participant> seats, BooleanSupplier settled, LaneWaits waits) {
        this(gameId, seats, settled, waits, TableRules.DEFAULTS);
    }

    /**
     * @param settled whether the services and projection have settled, so accepted state is current
     * @param tableRules the paradox rules the case plays under, announced to every seat
     */
    public HttpParticipantGateway(
            UUID gameId, List<Participant> seats, BooleanSupplier settled, LaneWaits waits, TableRules tableRules) {
        this(gameId, seats, settled, waits, tableRules, (_, _) -> {});
    }

    HttpParticipantGateway(
            UUID gameId,
            List<Participant> seats,
            BooleanSupplier settled,
            LaneWaits waits,
            TableRules tableRules,
            BiConsumer<Participant, PlayerGameStateResponse> terminal) {
        this.terminal = terminal;
        this.tableRules = tableRules;
        this.gameId = gameId;
        this.participants = new ConcurrentHashMap<>();
        seats.forEach(seat -> participants.put(seat.seatIndex(), seat));
        this.settled = settled;
        this.waits = waits;
    }

    UUID gameId() {
        return gameId;
    }

    List<Participant> seats() {
        return participants.values().stream()
                .sorted(Comparator.comparingInt(Participant::seatIndex))
                .toList();
    }

    @Override
    public EntitledObservation observe(int seatIndex) {
        var participant = participant(seatIndex);
        var state = state(participant);
        if (state.getPhase() == Phase.GAME_ENDED) {
            if (reported.add(seatIndex)) {
                terminal.accept(participant, state);
            }
            open.remove(seatIndex);
            return ObservationMapper.terminal(seatIndex, participant.playerId(), state, tableRules);
        }
        var owed = ObservationMapper.owed(seatIndex, participant.playerId(), state, tableRules)
                .orElseThrow(() -> new WindowClosedException(seatIndex));
        open.put(seatIndex, owed);
        return owed.observation();
    }

    @Override
    public SubmissionOutcome submit(int seatIndex, Candidate candidate) {
        if (candidate instanceof Candidate.ConfirmReady) {
            ready.add(seatIndex);
            return new SubmissionOutcome.Accepted();
        }
        var owed = open.get(seatIndex);
        if (owed == null) {
            throw new WindowClosedException(seatIndex);
        }
        var actor = participant(seatIndex);
        var sent = waits.now();
        try {
            if (candidate instanceof Candidate.RoundPlan plan) {
                return submitPlan(actor, owed, plan);
            }
            send(actor.action(), owed, candidate);
            return new SubmissionOutcome.Accepted();
        } catch (RestClientException e) {
            return ProblemCodes.outcomeOf(e);
        } finally {
            waits.waited(LaneWaits.Kind.ACKNOWLEDGEMENT, waits.now() - sent);
        }
    }

    @Override
    public Reconciliation reconcile(int seatIndex) {
        if (ready.contains(seatIndex)) {
            return new Reconciliation.Accepted(new Candidate.ConfirmReady());
        }
        var owed = open.get(seatIndex);
        if (owed == null) {
            throw new WindowClosedException(seatIndex);
        }
        if (!settled.getAsBoolean()) {
            return new Reconciliation.Pending();
        }
        var participant = participant(seatIndex);
        var state = state(participant);
        if (owed.observation().window() instanceof DecisionWindow.ActionRound) {
            return reconcilePlan(owed, state, participant.playerId(), plans.get(seatIndex));
        }
        return AcceptedState.accepted(owed.observation().window(), participant.playerId(), state)
                .<Reconciliation>map(Reconciliation.Accepted::new)
                .orElseGet(Reconciliation.NotAccepted::new);
    }

    private SubmissionOutcome submitPlan(Participant actor, ObservationMapper.Owed owed, Candidate.RoundPlan plan) {
        if (!(owed.observation().window() instanceof DecisionWindow.ActionRound)) {
            throw new WindowClosedException(actor.seatIndex());
        }
        var request = RoundPlanRequestMapper.request(gameId, actor.playerId(), owed.era(), owed.round(), plan);
        plans.put(actor.seatIndex(), new SentPlan(request.getPlanId(), plan));
        var response = actor.action().submitRoundPlan(gameId, owed.era(), owed.round(), request);
        var receipt = response.getBody();
        if (receipt == null
                || !request.getPlanId().equals(receipt.getPlanId())
                || receipt.getStatus() != SubmitRoundPlanResponse.StatusEnum.LOCKED) {
            return new SubmissionOutcome.Unacknowledged();
        }
        return new SubmissionOutcome.Accepted();
    }

    private static Reconciliation reconcilePlan(
            ObservationMapper.Owed owed, PlayerGameStateResponse state, UUID playerId, SentPlan sent) {
        var receipt = state.getMyRoundPlan();
        if (receipt == null
                || !Objects.equals(state.getEraNumber(), owed.era())
                || !Objects.equals(state.getRoundNumber(), owed.round())) {
            return new Reconciliation.Pending();
        }
        if (receipt.getPlanId() == null) {
            return state.getReadyPlayerIds() == null
                            || state.getReadyPlayerIds().contains(playerId)
                    ? new Reconciliation.Pending()
                    : new Reconciliation.NotAccepted();
        }
        if (sent == null || !sent.id().equals(receipt.getPlanId())) {
            return new Reconciliation.Pending();
        }
        return new Reconciliation.Accepted(sent.choice());
    }

    private void send(ActionApi action, ObservationMapper.Owed owed, Candidate candidate) {
        var era = owed.era();
        switch (candidate) {
            case Candidate.KeepHand(var cardInstanceIds) -> {
                var kept = new LinkedHashSet<>(cardInstanceIds);
                if (!(owed.observation().window() instanceof DecisionWindow.HandSelection hand)
                        || kept.size() != hand.keepCount()
                        || kept.size() != cardInstanceIds.size()
                        || !hand.deal().stream()
                                .map(DealtCard::cardInstanceId)
                                .toList()
                                .containsAll(kept)) {
                    throw new AttemptFailedException(
                            FailureCode.CONTRACT_MISMATCH, "The selected cards do not match the observed private deal");
                }
                action.selectHand(gameId, era, new HandSelectionRequest(kept));
            }
            case Candidate.Declare(var mode, var eventId, var outcomeId) ->
                action.recordActivistDeclaration(
                        gameId,
                        era,
                        new ActivistDeclarationRequest(
                                ActivistDeclarationMode.valueOf(mode.name()), eventId, outcomeId));
            case Candidate.Decline _ -> action.declineDeclaration(gameId, era);
            case Candidate.RoundPlan _, Candidate.PlayCard _, Candidate.PlaySpecial _, Candidate.Pass _ ->
                throw new AttemptFailedException(FailureCode.CONTRACT_MISMATCH, "A complete two-slot plan is required");
            case Candidate.PlayParadoxCard(var cardInstanceId, var target) ->
                action.submitParadoxResolutionCard(
                        gameId,
                        era,
                        new ParadoxResolutionCardRequest()
                                .actionType(ActionType.CARD)
                                .cardInstanceId(cardInstanceId)
                                .targetEventId(target.eventId())
                                .targetOutcomeId(target.outcomeId()));
            case Candidate.PassParadox _ ->
                action.submitParadoxResolutionCard(
                        gameId, era, new ParadoxResolutionCardRequest().actionType(ActionType.PASS));
            case Candidate.ConfirmReady _ -> throw new IllegalStateException("Terminal readiness sends nothing");
        }
    }

    /** The seat's own current game state, as its authenticated bot reads it. */
    PlayerGameStateResponse stateOf(int seatIndex) {
        return state(participant(seatIndex));
    }

    /**
     * The seat's game state, or empty while the projection does not hold the game yet: right after a game starts the
     * read side answers {@code 404} or {@code 503} until it has consumed the first events.
     */
    Optional<PlayerGameStateResponse> stateOnceProjected(int seatIndex) {
        try {
            return Optional.of(state(participant(seatIndex)));
        } catch (AttemptFailedException e) {
            if (e.getCause() instanceof RestClientResponseException response
                    && (response.getStatusCode().value() == 404
                            || response.getStatusCode().value() == 503)) {
                return Optional.empty();
            }
            throw e;
        }
    }

    private PlayerGameStateResponse state(Participant participant) {
        try {
            var response = participant.projection().getGameState(gameId);
            if (response.getBody() == null) {
                throw new AttemptFailedException(
                        FailureCode.CONTRACT_MISMATCH, "The projection returned no game state");
            }
            return response.getBody();
        } catch (RestClientException e) {
            throw new AttemptFailedException(
                    FailureCode.EXECUTION_FAILED,
                    "The game state of seat " + participant.seatIndex() + " could not be read: " + e.getMessage(),
                    e);
        }
    }

    private Participant participant(int seatIndex) {
        var participant = participants.get(seatIndex);
        if (participant == null) {
            throw new AttemptFailedException(FailureCode.CONTRACT_MISMATCH, "Unknown seat " + seatIndex);
        }
        return participant;
    }
}
