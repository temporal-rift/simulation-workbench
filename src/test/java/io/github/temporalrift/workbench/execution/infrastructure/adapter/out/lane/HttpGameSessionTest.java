package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

import io.github.temporalrift.workbench.execution.domain.port.out.CaseLane;
import io.github.temporalrift.workbench.execution.domain.port.out.EvidenceLedger;
import io.github.temporalrift.workbench.execution.domain.port.out.GameEventObserver;
import io.github.temporalrift.workbench.execution.domain.run.AttemptFailedException;
import io.github.temporalrift.workbench.execution.domain.run.CaseRules;
import io.github.temporalrift.workbench.execution.domain.run.GameProgress;
import io.github.temporalrift.workbench.execution.domain.run.SeatPlan;
import io.github.temporalrift.workbench.execution.domain.run.WinType;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.ActionApi;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.control.SimulationExecutionApi;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.control.model.ClockAcknowledgement;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.control.model.ClockAdvance;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.control.model.ExecutionCheckpoint;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.control.model.ExecutionState;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.control.model.SourceWatermark;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.ProjectionApi;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.Faction;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.FinalScore;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.GameResult;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.GameWinner;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.MatchPoints;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.Phase;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.PlayerGameStateResponse;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.WinCondition;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.scoring.ScoringApi;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.scoring.model.PlayerScore;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.scoring.model.ScoresResponse;
import io.github.temporalrift.workbench.execution.support.StubEventObserver;
import io.github.temporalrift.workbench.shared.execution.FailureCode;
import io.github.temporalrift.workbench.shared.game.EndReason;

class HttpGameSessionTest {

    private static final UUID CASE_KEY = new UUID(5, 5);
    private static final String DIGEST = "a".repeat(64);
    private static final String RULES_DIGEST = "e".repeat(64);
    private static final OffsetDateTime EPOCH = OffsetDateTime.parse("2026-01-01T00:00:00Z");
    private static final UUID GAME = ProjectionStates.GAME;
    private static final Duration POLL = Duration.ofMillis(50);
    private static final EvidenceLedger.SourcePartition GAME_EVENTS =
            new EvidenceLedger.SourcePartition("game.events", 0);
    private static final EvidenceLedger.SourcePartition TIMELINE_EVENTS =
            new EvidenceLedger.SourcePartition("timeline.events", 0);
    private static final List<io.github.temporalrift.workbench.shared.game.Faction> FACTIONS = List.of(
            io.github.temporalrift.workbench.shared.game.Faction.ERASERS,
            io.github.temporalrift.workbench.shared.game.Faction.PROPHETS,
            io.github.temporalrift.workbench.shared.game.Faction.WEAVERS);

    private final Map<Integer, ProjectionApi> projections = new HashMap<>();
    private final Map<Integer, PlayerGameStateResponse> states = new HashMap<>();
    private final SimulationExecutionApi gameControl = mock(SimulationExecutionApi.class);
    private final SimulationExecutionApi timelineControl = mock(SimulationExecutionApi.class);
    private final ScoringApi scoring = mock(ScoringApi.class);
    private final MockClock clock = new MockClock();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock);
    private final LaneWaits waits = new LaneWaits(registry);
    private final AtomicInteger sleeps = new AtomicInteger();
    private Runnable onSleep = () -> {};
    private final StubEventObserver events = new StubEventObserver();
    private HttpGameSession session;
    private HttpParticipantGateway gateway;
    private CaseLane.CaseContext context;

    @BeforeEach
    void setUp() {
        var seats = new ArrayList<HttpParticipantGateway.Participant>();
        var plans = new ArrayList<SeatPlan>();
        for (var seat = 0; seat < 3; seat++) {
            var projection = mock(ProjectionApi.class);
            projections.put(seat, projection);
            seats.add(new HttpParticipantGateway.Participant(seat, player(seat), projection, mock(ActionApi.class)));
            plans.add(new SeatPlan(seat, FACTIONS.get(seat), "random", "1.0.0"));
            setState(seat, handSelection());
        }
        gateway = new HttpParticipantGateway(GAME, seats, () -> true, waits);
        context = new CaseLane.CaseContext(
                new UUID(1, 1),
                new UUID(2, 2),
                CASE_KEY,
                "42",
                DIGEST,
                new CaseRules(new TreeMap<>(), RULES_DIGEST),
                plans,
                Instant.parse("2026-01-01T00:00:00Z"));
        session = sessionWith(new LaneEndpoints.Barrier(POLL, Duration.ofMillis(150)));
        checkpoints(true, null);
    }

    private HttpGameSession sessionWith(LaneEndpoints.Barrier barrier) {
        return new HttpGameSession(
                context,
                new HttpGameSession.ServiceControls(gameControl, timelineControl),
                gateway,
                gateway,
                scoring,
                new HttpGameSession.Pacing(barrier, this::sleep, waits),
                events);
    }

    @Test
    void anIterationThatSettlesReadsEachCheckpointAndEachSeatTwiceToConfirmTheSnapshot() {
        var once = session;
        // Each production read returns a separate response, so the confirming read compares equal copies.
        projections
                .values()
                .forEach(projection ->
                        when(projection.getGameState(GAME)).thenAnswer(_ -> ResponseEntity.ok(handSelection())));

        assertThat(once.poll()).isEqualTo(new GameProgress.Open(List.of(0, 1, 2)));

        verify(gameControl, times(2)).getSimulationCheckpoint();
        verify(timelineControl, times(2)).getSimulationCheckpoint();
        projections.values().forEach(projection -> verify(projection, times(2)).getGameState(GAME));
    }

    @Test
    void anEndingReusesTheStatesAndCheckpointsOfTheIterationThatSettled() {
        var once = session;
        endGame(GameResult.EndReasonEnum.WIN_CONDITION_MET, List.of(0), 3, 30, 20, 10);
        when(scoring.getScores(GAME)).thenReturn(ResponseEntity.ok(scores(30, 20, 10)));

        assertThat(once.ending()).isPresent();

        verify(gameControl, times(2)).getSimulationCheckpoint();
        verify(timelineControl, times(2)).getSimulationCheckpoint();
        projections.values().forEach(projection -> verify(projection, times(2)).getGameState(GAME));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void aRoundOpeningDuringTheSeatReadsIsNotReportedInPart(int lateSeat) {
        var before = ProjectionStates.base(Phase.RESOLUTION, 1);
        when(projections.get(lateSeat).getGameState(GAME))
                .thenReturn(ResponseEntity.ok(before), ResponseEntity.ok(handSelection()));

        assertThat(session.poll()).isEqualTo(new GameProgress.Open(List.of(0, 1, 2)));

        verify(projections.get(lateSeat), times(3)).getGameState(GAME);
    }

    @Test
    void aFirstReadThatUsesUpTheBarrierBudgetIsStillConfirmed() {
        projections
                .values()
                .forEach(projection -> when(projection.getGameState(GAME)).thenAnswer(_ -> {
                    clock.add(Duration.ofSeconds(1));
                    return ResponseEntity.ok(handSelection());
                }));

        assertThat(session.poll()).isEqualTo(new GameProgress.Open(List.of(0, 1, 2)));

        assertThat(sleeps.get()).isZero();
    }

    @Test
    void readsThatNeverAgreeAreNotSettledOnceTheBarrierTimeoutElapses() {
        var reads = new AtomicInteger();
        when(projections.get(0).getGameState(GAME)).thenAnswer(_ -> {
            clock.add(POLL);
            var state = ProjectionStates.base(Phase.RESOLUTION, 1);
            state.setRevision(reads.incrementAndGet());
            return ResponseEntity.ok(state);
        });

        assertThat(session.poll()).isInstanceOf(GameProgress.Waiting.class);
    }

    @Test
    void theClockAdvancesFromTheCheckpointsThePollJustSettledOn() {
        var once = session;
        var deadline = EPOCH.plusSeconds(30);
        for (var seat = 0; seat < 3; seat++) {
            setState(seat, ProjectionStates.base(Phase.RESOLUTION, 1));
        }
        when(gameControl.getSimulationCheckpoint())
                .thenReturn(ResponseEntity.ok(checkpoint(CASE_KEY, DIGEST, true, deadline, 4)));
        when(timelineControl.getSimulationCheckpoint())
                .thenReturn(ResponseEntity.ok(checkpoint(CASE_KEY, DIGEST, true, deadline, 7)));
        when(gameControl.advanceSimulationClock(any())).thenReturn(ResponseEntity.ok(new ClockAcknowledgement()));
        when(timelineControl.advanceSimulationClock(any())).thenReturn(ResponseEntity.ok(new ClockAcknowledgement()));

        assertThat(once.poll()).isInstanceOf(GameProgress.Waiting.class);
        once.advanceClock();

        var advance = ArgumentCaptor.forClass(ClockAdvance.class);
        verify(gameControl).advanceSimulationClock(advance.capture());
        assertThat(advance.getValue().getExpectedRevision()).isEqualTo(4L);
        verify(gameControl, times(2)).getSimulationCheckpoint();
        verify(timelineControl, times(2)).getSimulationCheckpoint();
    }

    @Test
    void theLogicalTimeIsReadAgainOnlyAfterTheClockMoved() {
        var once = session;
        var deadline = EPOCH.plusSeconds(30);
        when(gameControl.getSimulationCheckpoint())
                .thenReturn(ResponseEntity.ok(checkpoint(CASE_KEY, DIGEST, true, deadline, 4)));
        when(timelineControl.getSimulationCheckpoint())
                .thenReturn(ResponseEntity.ok(checkpoint(CASE_KEY, DIGEST, true, deadline, 4)));
        when(gameControl.advanceSimulationClock(any())).thenReturn(ResponseEntity.ok(new ClockAcknowledgement()));
        when(timelineControl.advanceSimulationClock(any())).thenReturn(ResponseEntity.ok(new ClockAcknowledgement()));

        once.poll();
        once.logicalTime();
        once.logicalTime();
        verify(gameControl, times(2)).getSimulationCheckpoint();

        once.advanceClock();
        once.logicalTime();
        verify(gameControl, times(3)).getSimulationCheckpoint();
    }

    @Test
    void aSettledGameReportsTheSeatsThatStillOweADecision() {
        var progress = session.poll();

        assertThat(progress).isEqualTo(new GameProgress.Open(List.of(0, 1, 2)));
    }

    @Test
    void acceptedStateIsNeverReadAsCurrentWhileTheServicesAreStillWorking() {
        checkpoints(false, null);

        var progress = session.poll();

        assertThat(progress).isInstanceOf(GameProgress.Waiting.class);
        assertThat(sleeps.get()).isEqualTo(3);
    }

    @Test
    void aSettleWaitAddsOneSampleOfEachBarrierKind() {
        session.poll();

        assertThat(waitSamples(LaneWaits.Kind.CAUSAL_BARRIER)).isEqualTo(1);
        assertThat(waitSamples(LaneWaits.Kind.PROJECTION_BARRIER)).isEqualTo(1);
    }

    @Test
    void aSettleWaitWhoseCheckpointReadFailsStillAddsItsSamples() {
        when(gameControl.getSimulationCheckpoint()).thenThrow(new RestClientException("down"));

        assertThatThrownBy(session::poll).isInstanceOf(AttemptFailedException.class);

        assertThat(waitSamples(LaneWaits.Kind.CAUSAL_BARRIER)).isEqualTo(1);
        assertThat(waitSamples(LaneWaits.Kind.PROJECTION_BARRIER)).isEqualTo(1);
    }

    private long waitSamples(LaneWaits.Kind kind) {
        return registry.get("workbench.lane.wait")
                .tag("kind", kind.name())
                .timer()
                .count();
    }

    @Test
    void aGameWhoseConsumersAreAtTheEndOffsetsSettlesOnTheFirstPollWithoutPausing() {
        events.endOffsets(Map.of(GAME_EVENTS, 5L, TIMELINE_EVENTS, 3L));
        watermarks(5, 3, 5, 3);

        assertThat(session.poll()).isEqualTo(new GameProgress.Open(List.of(0, 1, 2)));

        assertThat(sleeps.get()).isZero();
    }

    @Test
    void aConsumerGroupOneRecordBehindIsNotSettledHoweverLongTheProjectionHasBeenUnchanged() {
        events.endOffsets(Map.of(GAME_EVENTS, 5L));
        watermarks(5, 0, 4, 0);

        assertThat(session.poll()).isInstanceOf(GameProgress.Waiting.class);
        assertThat(sleeps.get()).isEqualTo(3);

        watermarks(5, 0, 5, 0);
        sleeps.set(0);
        assertThat(session.poll()).isEqualTo(new GameProgress.Open(List.of(0, 1, 2)));
        assertThat(sleeps.get()).isZero();
    }

    @Test
    void aGroupSettlesOnTheFirstPollAfterItCommitsTheRecord() {
        events.endOffsets(Map.of(GAME_EVENTS, 5L));
        watermarks(5, 0, 4, 0);
        onSleep = () -> watermarks(5, 0, 5, 0);

        assertThat(session.poll()).isEqualTo(new GameProgress.Open(List.of(0, 1, 2)));

        assertThat(sleeps.get()).isEqualTo(1);
    }

    @Test
    void aGameServiceGroupBehindOnTheTimelineTopicIsNotSettled() {
        events.endOffsets(Map.of(TIMELINE_EVENTS, 7L));
        watermarks(0, 6, 0, 7);

        assertThat(session.poll()).isInstanceOf(GameProgress.Waiting.class);
    }

    @Test
    void aReadServiceGroupBehindIsNotSettled() {
        events.endOffsets(Map.of(GAME_EVENTS, 5L)).readSideApplied(false);
        watermarks(5, 0, 5, 0);

        assertThat(session.poll()).isInstanceOf(GameProgress.Waiting.class);
        projections.values().forEach(projection -> verify(projection, never()).getGameState(GAME));
    }

    @Test
    void anObserverBehindTheEndOfASourceIsNotSettled() {
        events.caughtUp(false);

        assertThat(session.poll()).isInstanceOf(GameProgress.Waiting.class);
    }

    @Test
    void theTimeBudgetDoesNotShrinkWhenThePollIntervalDoes() {
        events.readSideApplied(false);
        var fast = sessionWith(new LaneEndpoints.Barrier(Duration.ofMillis(5), Duration.ofMillis(150)));

        assertThat(fast.poll()).isInstanceOf(GameProgress.Waiting.class);

        assertThat(sleeps.get()).isEqualTo(30);
    }

    @Test
    void aProjectionThatLagsACommandByOnePollIsNotSettledOnItsPreCommandState() {
        assertThat(session.poll()).isEqualTo(new GameProgress.Open(List.of(0, 1, 2)));
        var afterCommand = ProjectionStates.base(Phase.RESOLUTION, 1);
        afterCommand.setRevision(2);
        var applied = new AtomicBoolean();
        for (var seat = 0; seat < 3; seat++) {
            when(projections.get(seat).getGameState(GAME))
                    .thenAnswer(_ -> ResponseEntity.ok(applied.get() ? afterCommand : handSelection()));
        }
        events.endOffsets(Map.of(GAME_EVENTS, 6L));
        watermarks(6, 0, 5, 0);
        onSleep = () -> {
            watermarks(6, 0, 6, 0);
            applied.set(true);
        };

        assertThat(session.poll()).isInstanceOf(GameProgress.Waiting.class);
    }

    /** The game service's groups on the two topics, then the timeline service's. */
    private void watermarks(long gameOnGame, long gameOnTimeline, long timelineOnGame, long timelineOnTimeline) {
        var game = checkpoint(CASE_KEY, DIGEST, true, null, 0)
                .sourceWatermarks(List.of(
                        watermark("game-service.a", "game.events", gameOnGame),
                        watermark("game-service.b", "timeline.events", gameOnTimeline)));
        var timeline = checkpoint(CASE_KEY, DIGEST, true, null, 0)
                .sourceWatermarks(List.of(
                        watermark("timeline-service.a", "game.events", timelineOnGame),
                        watermark("timeline-service.b", "timeline.events", timelineOnTimeline)));
        when(gameControl.getSimulationCheckpoint()).thenReturn(ResponseEntity.ok(game));
        when(timelineControl.getSimulationCheckpoint()).thenReturn(ResponseEntity.ok(timeline));
    }

    private static SourceWatermark watermark(String group, String topic, long next) {
        return new SourceWatermark().groupId(group).topic(topic).partition(0).nextOffset(next);
    }

    private void sleep(Duration duration) {
        sleeps.incrementAndGet();
        clock.add(duration);
        onSleep.run();
    }

    @Test
    void aSeatWithNothingOwedMeansTheGameIsWaitingOnTheServices() {
        for (var seat = 0; seat < 3; seat++) {
            setState(seat, ProjectionStates.base(Phase.RESOLUTION, 1));
        }

        assertThat(session.poll()).isInstanceOf(GameProgress.Waiting.class);
    }

    @Test
    void anEndedGameIsReported() {
        for (var seat = 0; seat < 3; seat++) {
            setState(seat, ProjectionStates.base(Phase.GAME_ENDED, 3));
        }

        assertThat(session.poll()).isInstanceOf(GameProgress.Ended.class);
    }

    @Test
    void aCheckpointForAnotherCaseOrManifestIsConfigurationDrift() {
        when(gameControl.getSimulationCheckpoint())
                .thenReturn(ResponseEntity.ok(checkpoint(new UUID(9, 9), DIGEST, true, null, 0)));

        assertThatThrownBy(session::poll)
                .isInstanceOfSatisfying(
                        AttemptFailedException.class,
                        e -> assertThat(e.failure().code()).isEqualTo(FailureCode.CONFIGURATION_DRIFT));

        when(gameControl.getSimulationCheckpoint())
                .thenReturn(ResponseEntity.ok(checkpoint(CASE_KEY, "b".repeat(64), true, null, 0)));
        assertThatThrownBy(session::poll)
                .isInstanceOfSatisfying(
                        AttemptFailedException.class,
                        e -> assertThat(e.failure().code()).isEqualTo(FailureCode.CONFIGURATION_DRIFT));
    }

    @Test
    void aCheckpointWithOtherRulesIsConfigurationDrift() {
        when(timelineControl.getSimulationCheckpoint())
                .thenReturn(ResponseEntity.ok(
                        checkpoint(CASE_KEY, DIGEST, true, null, 0).rulesDigest("f".repeat(64))));

        assertThatThrownBy(session::poll).isInstanceOfSatisfying(AttemptFailedException.class, e -> {
            assertThat(e.failure().code()).isEqualTo(FailureCode.CONFIGURATION_DRIFT);
            assertThat(e.failure().message()).contains("rules");
        });
    }

    @Test
    void theClockAdvancesBothServicesToTheEarliestDeadline() {
        var gameDeadline = EPOCH.plusSeconds(90);
        var timelineDeadline = EPOCH.plusSeconds(30);
        when(gameControl.getSimulationCheckpoint())
                .thenReturn(ResponseEntity.ok(checkpoint(CASE_KEY, DIGEST, true, gameDeadline, 4)));
        when(timelineControl.getSimulationCheckpoint())
                .thenReturn(ResponseEntity.ok(checkpoint(CASE_KEY, DIGEST, true, timelineDeadline, 7)));
        when(gameControl.advanceSimulationClock(any())).thenReturn(ResponseEntity.ok(new ClockAcknowledgement()));
        when(timelineControl.advanceSimulationClock(any())).thenReturn(ResponseEntity.ok(new ClockAcknowledgement()));

        session.advanceClock();

        var game = ArgumentCaptor.forClass(ClockAdvance.class);
        var timeline = ArgumentCaptor.forClass(ClockAdvance.class);
        verify(gameControl).advanceSimulationClock(game.capture());
        verify(timelineControl).advanceSimulationClock(timeline.capture());
        assertThat(game.getValue().getTargetTime()).isEqualTo(timelineDeadline);
        assertThat(game.getValue().getExpectedRevision()).isEqualTo(4L);
        assertThat(timeline.getValue().getTargetTime()).isEqualTo(timelineDeadline);
        assertThat(timeline.getValue().getExpectedRevision()).isEqualTo(7L);
        assertThat(game.getValue().getOperationId())
                .isNotEqualTo(timeline.getValue().getOperationId());
    }

    @Test
    void repeatingAnAdvanceReusesItsOperationIdentitySoItIsIdempotent() {
        var deadline = EPOCH.plusSeconds(30);
        when(gameControl.getSimulationCheckpoint())
                .thenReturn(ResponseEntity.ok(checkpoint(CASE_KEY, DIGEST, true, deadline, 4)));
        when(timelineControl.getSimulationCheckpoint())
                .thenReturn(ResponseEntity.ok(checkpoint(CASE_KEY, DIGEST, true, deadline, 4)));
        when(gameControl.advanceSimulationClock(any())).thenReturn(ResponseEntity.ok(new ClockAcknowledgement()));
        when(timelineControl.advanceSimulationClock(any())).thenReturn(ResponseEntity.ok(new ClockAcknowledgement()));

        session.advanceClock();
        session.advanceClock();

        var game = ArgumentCaptor.forClass(ClockAdvance.class);
        verify(gameControl, times(2)).advanceSimulationClock(game.capture());
        assertThat(game.getAllValues().get(0).getOperationId())
                .isEqualTo(game.getAllValues().get(1).getOperationId());
    }

    @Test
    void aServiceAlreadyAtTheTargetIsNotAdvancedAgain() {
        var deadline = EPOCH.plusSeconds(30);
        when(gameControl.getSimulationCheckpoint())
                .thenReturn(ResponseEntity.ok(
                        checkpoint(CASE_KEY, DIGEST, true, deadline, 4).logicalTime(deadline)));
        when(timelineControl.getSimulationCheckpoint())
                .thenReturn(ResponseEntity.ok(checkpoint(CASE_KEY, DIGEST, true, deadline, 4)));
        when(timelineControl.advanceSimulationClock(any())).thenReturn(ResponseEntity.ok(new ClockAcknowledgement()));

        session.advanceClock();

        verify(gameControl, never()).advanceSimulationClock(any());
        verify(timelineControl).advanceSimulationClock(any());
    }

    @Test
    void aStaleRevisionIsReReadAndRetriedButARegressionFailsTheAttempt() {
        var deadline = EPOCH.plusSeconds(30);
        when(gameControl.getSimulationCheckpoint())
                .thenReturn(ResponseEntity.ok(checkpoint(CASE_KEY, DIGEST, true, deadline, 4)));
        when(timelineControl.getSimulationCheckpoint())
                .thenReturn(ResponseEntity.ok(checkpoint(CASE_KEY, DIGEST, true, deadline, 4)));
        when(gameControl.advanceSimulationClock(any()))
                .thenThrow(problem(HttpStatus.CONFLICT, "{\"code\":\"STALE_EXECUTION_REVISION\"}"))
                .thenReturn(ResponseEntity.ok(new ClockAcknowledgement()));
        when(timelineControl.advanceSimulationClock(any())).thenReturn(ResponseEntity.ok(new ClockAcknowledgement()));

        session.advanceClock();

        verify(gameControl, times(2)).advanceSimulationClock(any());

        when(gameControl.advanceSimulationClock(any()))
                .thenThrow(problem(HttpStatus.UNPROCESSABLE_CONTENT, "{\"code\":\"CLOCK_REGRESSION\"}"));
        assertThatThrownBy(session::advanceClock)
                .isInstanceOfSatisfying(
                        AttemptFailedException.class,
                        e -> assertThat(e.failure().message()).contains("CLOCK_REGRESSION"));
    }

    @Test
    void withNoDeadlineThereIsNothingToAdvanceAndTheSessionJustWaits() {
        session.advanceClock();

        verify(gameControl, never()).advanceSimulationClock(any());
        verify(timelineControl, never()).advanceSimulationClock(any());
        assertThat(sleeps.get()).isEqualTo(1);
    }

    @Test
    void aReconciledEndingCarriesWinnersScoresAndErasBySeat() {
        endGame(GameResult.EndReasonEnum.WIN_CONDITION_MET, List.of(0), 3, 30, 20, 10);
        when(scoring.getScores(GAME)).thenReturn(ResponseEntity.ok(scores(30, 20, 10)));

        var ending = session.ending().orElseThrow();

        assertThat(ending.endReason()).isEqualTo(EndReason.WIN_CONDITION_MET);
        assertThat(ending.eras()).isEqualTo(3);
        assertThat(ending.winners()).singleElement().satisfies(winner -> {
            assertThat(winner.seatIndex()).isZero();
            assertThat(winner.faction()).isEqualTo(io.github.temporalrift.workbench.shared.game.Faction.ERASERS);
            assertThat(winner.winType()).isEqualTo(WinType.SCORE_THRESHOLD);
        });
        assertThat(ending.finalScores())
                .extracting(score -> score.seatIndex() + ":" + score.faction() + ":" + score.score())
                .containsExactly("0:ERASERS:30", "1:PROPHETS:20", "2:WEAVERS:10");
    }

    @Test
    void aPlacementEndingRetainsExactMatchPointsBySeat() {
        endGame(GameResult.EndReasonEnum.TIMELINE_STABILIZED, List.of(0), 3, 30, 20, 10);
        states.values().forEach(state -> {
            var scores = state.getResult().getFinalScores();
            scores.get(0).setMatchPoints(new MatchPoints(5, 2));
            scores.get(1).setMatchPoints(new MatchPoints(2, 1));
            scores.get(2).setMatchPoints(new MatchPoints(0, 1));
        });
        var other = states.get(1).getResult();
        other.getFinalScores().getFirst().setMatchPoints(new MatchPoints(10, 4));
        other.setFinalScores(other.getFinalScores().reversed());
        when(scoring.getScores(GAME)).thenReturn(ResponseEntity.ok(scores(30, 20, 10)));

        var ending = session.ending().orElseThrow();

        assertThat(ending.finalScores())
                .extracting(score -> score.matchPoints().numerator() + "/"
                        + score.matchPoints().denominator())
                .containsExactly("5/2", "2/1", "0/1");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aPlacementEndingWaitsForParticipantsToAgreeOnMatchPoints(boolean missing) {
        endGame(GameResult.EndReasonEnum.TIMELINE_STABILIZED, List.of(0), 3, 30, 20, 10);
        states.values()
                .forEach(state -> state.getResult().getFinalScores().getFirst().setMatchPoints(new MatchPoints(5, 2)));
        states.get(1).getResult().getFinalScores().getFirst().setMatchPoints(missing ? null : new MatchPoints(2, 1));

        assertThat(session.ending()).isEmpty();
    }

    @Test
    void aWinnerCarriesEveryConditionTheProjectionLists() {
        endGame(GameResult.EndReasonEnum.WIN_CONDITION_MET, List.of(0), 3, 30, 20, 10);
        states.values()
                .forEach(state -> state.getResult()
                        .getWinners()
                        .getFirst()
                        .setWinConditions(new java.util.LinkedHashSet<>(
                                List.of(WinCondition.SCORE_THRESHOLD, WinCondition.FACTION_OBJECTIVE))));
        when(scoring.getScores(GAME)).thenReturn(ResponseEntity.ok(scores(30, 20, 10)));

        var ending = session.ending().orElseThrow();

        assertThat(ending.winners().getFirst().winConditions())
                .containsExactly(WinType.SCORE_THRESHOLD, WinType.FACTION_OBJECTIVE);
    }

    @Test
    void aProjectionWithoutTheListFallsBackToTheWinType() {
        endGame(GameResult.EndReasonEnum.WIN_CONDITION_MET, List.of(0), 3, 30, 20, 10);
        states.values()
                .forEach(state ->
                        state.getResult().getWinners().getFirst().setWinType(GameWinner.WinTypeEnum.FACTION_OBJECTIVE));
        when(scoring.getScores(GAME)).thenReturn(ResponseEntity.ok(scores(30, 20, 10)));

        var ending = session.ending().orElseThrow();

        assertThat(ending.winners().getFirst().winConditions()).containsExactly(WinType.FACTION_OBJECTIVE);
    }

    @Test
    void aSpecialEndingWinnerHasNoConditions() {
        endGame(GameResult.EndReasonEnum.TIMELINE_STABILIZED, List.of(0, 1), 3, 30, 20, 10);
        states.values().forEach(state -> state.getResult().getWinners().forEach(w -> w.setWinType(null)));
        when(scoring.getScores(GAME)).thenReturn(ResponseEntity.ok(scores(30, 20, 10)));

        var ending = session.ending().orElseThrow();

        assertThat(ending.winners())
                .isNotEmpty()
                .allSatisfy(winner -> assertThat(winner.winConditions()).isEmpty());
    }

    @Test
    void anAbandonedGameEndsWithoutWinnersAndStillHasItsScores() {
        endGame(GameResult.EndReasonEnum.ALL_PLAYERS_ABANDONED, List.of(), 2, 30, 20, 10);
        when(scoring.getScores(GAME)).thenReturn(ResponseEntity.ok(scores(30, 20, 10)));

        var ending = session.ending().orElseThrow();

        assertThat(ending.endReason()).isEqualTo(EndReason.ALL_PLAYERS_ABANDONED);
        assertThat(ending.winners()).isEmpty();
        assertThat(ending.finalScores()).hasSize(3);
    }

    @Test
    void specialEndingWinnersHaveNoWinType() {
        endGame(GameResult.EndReasonEnum.TIMELINE_COLLAPSED, List.of(1, 2), 5, 30, 20, 20);
        states.values().forEach(state -> state.getResult().getWinners().forEach(w -> w.setWinType(null)));
        when(scoring.getScores(GAME)).thenReturn(ResponseEntity.ok(scores(30, 20, 20)));

        var ending = session.ending().orElseThrow();

        assertThat(ending.winners()).hasSize(2);
        assertThat(ending.winners())
                .allSatisfy(winner -> assertThat(winner.winType()).isNull());
    }

    @Test
    void scoreEvidenceThatIsMissingOrDisagreesKeepsTheCaseUnreconciled() {
        endGame(GameResult.EndReasonEnum.WIN_CONDITION_MET, List.of(0), 3, 30, 20, 10);

        when(scoring.getScores(GAME)).thenThrow(new ResourceAccessException("down"));
        assertThat(session.ending()).isEmpty();

        doReturn(ResponseEntity.ok(scores(30, 20, 9))).when(scoring).getScores(GAME);
        assertThat(session.ending()).isEmpty();
    }

    @Test
    void aGameEndedFactThatHasNotBeenObservedYetKeepsTheCaseIncompleteInsteadOfScoringZero() {
        endGame(GameResult.EndReasonEnum.WIN_CONDITION_MET, List.of(0), 3, 30, 20, 10);
        events.gameEnded(null);
        when(scoring.getScores(GAME)).thenReturn(ResponseEntity.ok(scores(30, 20, 10)));

        assertThat(session.ending()).isEmpty();

        published("WIN_CONDITION_MET", 30, 20, 10);
        assertThat(session.ending()).isPresent();
    }

    @Test
    void aGameEndedFactThatDisagreesWithTheParticipantResultKeepsTheEndingOpen() {
        endGame(GameResult.EndReasonEnum.WIN_CONDITION_MET, List.of(0), 3, 30, 20, 10);
        when(scoring.getScores(GAME)).thenReturn(ResponseEntity.ok(scores(30, 20, 10)));

        published("WIN_CONDITION_MET", 30, 20, 0);
        assertThat(session.ending()).isEmpty();

        published("TIMELINE_COLLAPSED", 30, 20, 10);
        assertThat(session.ending()).isEmpty();
    }

    @Test
    void aProjectionThatDoesNotHoldTheGameYetKeepsItUnsettledInsteadOfFailingTheAttempt() {
        when(projections.get(0).getGameState(GAME))
                .thenThrow(
                        HttpClientErrorException.create(HttpStatus.NOT_FOUND, "", new HttpHeaders(), new byte[0], null))
                .thenReturn(ResponseEntity.ok(states.get(0)));

        assertThat(session.isSettled()).isFalse();
        assertThat(session.poll()).isInstanceOf(GameProgress.Open.class);
    }

    @Test
    void anObserverThatHasNotReachedTheEndOfItsSourcesKeepsTheGameUnsettled() {
        events.caughtUp(false);

        assertThat(session.isSettled()).isFalse();
        assertThat(session.poll()).isInstanceOf(GameProgress.Waiting.class);

        events.caughtUp(true);
        assertThat(session.isSettled()).isTrue();
    }

    @Test
    void theLogicalTimeComesFromTheGameServiceCheckpoint() {
        assertThat(session.logicalTime()).isEqualTo(EPOCH.toInstant());
    }

    @Test
    void resultsThatDifferBetweenSeatsAreNotAuthoritativeYet() {
        endGame(GameResult.EndReasonEnum.WIN_CONDITION_MET, List.of(0), 3, 30, 20, 10);
        states.get(2).getResult().setWinners(List.of(winner(1)));
        when(scoring.getScores(GAME)).thenReturn(ResponseEntity.ok(scores(30, 20, 10)));

        assertThat(session.ending()).isEmpty();
    }

    @Test
    void seatsThatDisagreeOnAWinnersTypeAreNotAuthoritativeYet() {
        endGame(GameResult.EndReasonEnum.WIN_CONDITION_MET, List.of(0), 3, 30, 20, 10);
        states.get(1).getResult().getWinners().getFirst().setWinType(GameWinner.WinTypeEnum.FACTION_OBJECTIVE);
        when(scoring.getScores(GAME)).thenReturn(ResponseEntity.ok(scores(30, 20, 10)));

        assertThat(session.ending()).isEmpty();
    }

    @Test
    void aSeatThatHasNotSeenTheEndYetKeepsTheEndingOpen() {
        endGame(GameResult.EndReasonEnum.WIN_CONDITION_MET, List.of(0), 3, 30, 20, 10);
        setState(1, ProjectionStates.base(Phase.RESOLUTION, 3));
        when(scoring.getScores(GAME)).thenReturn(ResponseEntity.ok(scores(30, 20, 10)));

        assertThat(session.ending()).isEmpty();
    }

    @Test
    void aWinnerRevealedAsAnotherFactionThanPlannedIsConfigurationDrift() {
        endGame(GameResult.EndReasonEnum.WIN_CONDITION_MET, List.of(0), 3, 30, 20, 10);
        states.values()
                .forEach(state -> state.getResult().getWinners().getFirst().setFaction(Faction.WEAVERS));
        when(scoring.getScores(GAME)).thenReturn(ResponseEntity.ok(scores(30, 20, 10)));

        assertThatThrownBy(session::ending)
                .isInstanceOfSatisfying(
                        AttemptFailedException.class,
                        e -> assertThat(e.failure().code()).isEqualTo(FailureCode.CONFIGURATION_DRIFT));
    }

    private void endGame(
            GameResult.EndReasonEnum reason, List<Integer> winners, int era, int first, int second, int third) {
        for (var seat = 0; seat < 3; seat++) {
            var state = ProjectionStates.base(Phase.GAME_ENDED, era);
            state.setResult(new GameResult(
                    reason,
                    winners.stream().map(HttpGameSessionTest::winner).toList(),
                    List.of(
                            new FinalScore(player(0), first),
                            new FinalScore(player(1), second),
                            new FinalScore(player(2), third)),
                    GameResult.RevealBoundaryEnum.FACTIONS_AND_SCORES_PUBLIC));
            setState(seat, state);
        }
        published(reason.name(), first, second, third);
    }

    /** The GameEnded fact the observer retained from the broker. */
    private void published(String reason, int first, int second, int third) {
        events.gameEnded(new GameEventObserver.GameEnded(
                io.github.temporalrift.workbench.shared.game.EndReason.valueOf(reason),
                Map.of(player(0), first, player(1), second, player(2), third)));
    }

    private static GameWinner winner(int seat) {
        var winner = new GameWinner(player(seat));
        winner.setFaction(Faction.valueOf(FACTIONS.get(seat).name()));
        winner.setWinType(GameWinner.WinTypeEnum.SCORE_THRESHOLD);
        return winner;
    }

    private static ScoresResponse scores(int first, int second, int third) {
        return new ScoresResponse(
                GAME,
                3,
                List.of(
                        new PlayerScore(player(0), "bot-0", first),
                        new PlayerScore(player(1), "bot-1", second),
                        new PlayerScore(player(2), "bot-2", third)));
    }

    private void checkpoints(boolean drained, OffsetDateTime nextDeadline) {
        when(gameControl.getSimulationCheckpoint())
                .thenReturn(ResponseEntity.ok(checkpoint(CASE_KEY, DIGEST, drained, nextDeadline, 0)));
        when(timelineControl.getSimulationCheckpoint())
                .thenReturn(ResponseEntity.ok(checkpoint(CASE_KEY, DIGEST, drained, nextDeadline, 0)));
    }

    private static ExecutionCheckpoint checkpoint(
            UUID caseKey, String digest, boolean drained, OffsetDateTime nextDeadline, long revision) {
        return new ExecutionCheckpoint()
                .caseKey(caseKey)
                .manifestDigest(digest)
                .rulesDigest(RULES_DIGEST)
                .revision(revision)
                .logicalTime(EPOCH)
                .gameId(GAME)
                .state(ExecutionState.ACTIVE)
                .drained(drained)
                .outboxPending(0)
                .continuationsPending(0)
                .dueTimersPending(0)
                .nextDeadline(nextDeadline);
    }

    private void setState(int seat, PlayerGameStateResponse state) {
        states.put(seat, state);
        when(projections.get(seat).getGameState(GAME)).thenReturn(ResponseEntity.ok(state));
    }

    private static PlayerGameStateResponse handSelection() {
        return ProjectionStates.handSelection(1);
    }

    private static UUID player(int seat) {
        return ProjectionStates.id(seat + 1L);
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
