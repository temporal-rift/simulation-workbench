package io.github.temporalrift.workbench.analysis.infrastructure.adapter.out.execution;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import io.github.temporalrift.asyncapi.actionevents.GeneratedChannelContract;
import io.github.temporalrift.asyncapi.actionevents.GeneratedChannelContract.ActionRoundStartedPayload;
import io.github.temporalrift.asyncapi.actionevents.GeneratedChannelContract.ActivistDeclarationRecordedPayload;
import io.github.temporalrift.asyncapi.actionevents.GeneratedChannelContract.DeclarationOptionsOfferedPayload;
import io.github.temporalrift.asyncapi.actionevents.GeneratedChannelContract.ParadoxResolutionCardPlayedPayload;
import io.github.temporalrift.asyncapi.actionevents.GeneratedChannelContract.ParadoxResolutionCardsOfferedPayload;
import io.github.temporalrift.asyncapi.scoringevents.GeneratedChannelContract.ObjectiveMarksBankedPayload;
import io.github.temporalrift.asyncapi.sessionevents.GeneratedChannelContract.FactionAssignedPayload;
import io.github.temporalrift.asyncapi.sessionevents.GeneratedChannelContract.HandDealtPayload;
import io.github.temporalrift.asyncapi.sessionevents.GeneratedChannelContract.HandSelectedPayload;
import io.github.temporalrift.asyncapi.timelineevents.GeneratedChannelContract.ParadoxCascadedPayload;
import io.github.temporalrift.asyncapi.timelineevents.GeneratedChannelContract.ParadoxDetectedPayload;
import io.github.temporalrift.asyncapi.timelineevents.GeneratedChannelContract.ParadoxResolvedPayload;
import io.github.temporalrift.asyncapi.timelineevents.GeneratedChannelContract.SpecialRejectedPayload;
import io.github.temporalrift.workbench.analysis.domain.game.AnalyzedCase;
import io.github.temporalrift.workbench.analysis.domain.game.CardKey;
import io.github.temporalrift.workbench.analysis.domain.game.CaseOutcome;
import io.github.temporalrift.workbench.analysis.domain.game.GameEvent;
import io.github.temporalrift.workbench.analysis.domain.game.GameRecord;
import io.github.temporalrift.workbench.analysis.domain.game.ParadoxType;
import io.github.temporalrift.workbench.analysis.domain.game.SeatPolicy;
import io.github.temporalrift.workbench.analysis.domain.game.WinPath;
import io.github.temporalrift.workbench.analysis.domain.port.out.RunSource;
import io.github.temporalrift.workbench.execution.CaseEvidence;
import io.github.temporalrift.workbench.execution.RunCase;
import io.github.temporalrift.workbench.execution.RunCatalog;
import io.github.temporalrift.workbench.execution.RunSummary;
import io.github.temporalrift.workbench.execution.domain.evidence.ObservedEvent;
import io.github.temporalrift.workbench.execution.domain.evidence.StepOutcome;
import io.github.temporalrift.workbench.execution.domain.evidence.StepRecord;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow;
import io.github.temporalrift.workbench.shared.game.CardGrade;
import io.github.temporalrift.workbench.shared.game.CardType;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.game.SpecialAction;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.out.persistence.StoredJson;
import io.github.temporalrift.workbench.shared.window.WindowRef;

/**
 * Reads runs through the execution module's public API and turns a counting game's retained evidence into the
 * typed record analysis works on. Events name players; each faction occurs once per game, so a player's assigned
 * faction identifies its seat.
 */
public class RunSourceAdapter implements RunSource {

    private final RunCatalog catalog;
    private final StoredJson json;

    public RunSourceAdapter(RunCatalog catalog, StoredJson json) {
        this.catalog = catalog;
        this.json = json;
    }

    @Override
    public Optional<UUID> experimentOf(UUID runId) {
        return catalog.run(runId).map(RunSummary::experimentId);
    }

    @Override
    public List<AnalyzedCase> cases(UUID runId) {
        return catalog.cases(runId).stream().map(RunSourceAdapter::analyzed).toList();
    }

    @Override
    public Optional<GameRecord> countingGame(UUID runId, AnalyzedCase analyzedCase) {
        return catalog.evidence(runId, analyzedCase.caseId()).map(evidence -> gameRecord(analyzedCase, evidence));
    }

    private static AnalyzedCase analyzed(RunCase runCase) {
        return new AnalyzedCase(
                runCase.caseId(),
                runCase.variantLabel(),
                runCase.tableId(),
                runCase.seed(),
                runCase.playerCount(),
                runCase.seats().stream()
                        .map(seat -> new SeatPolicy(seat.policyId(), seat.policyVersion(), seat.policyDigest()))
                        .toList(),
                runCase.seats().stream().map(RunCase.Seat::faction).toList(),
                runCase.state(),
                runCase.result() == null ? null : outcome(runCase),
                runCase.failureCode());
    }

    private static CaseOutcome outcome(RunCase runCase) {
        var result = runCase.result();
        var scores = new ArrayList<Integer>();
        runCase.seats().forEach(seat -> scores.add(0));
        result.finalScores().forEach(score -> scores.set(score.seatIndex(), score.score()));
        var paths = new HashMap<Integer, WinPath>();
        result.winnerSeats().forEach(seat -> {
            var type = result.winTypes().get(seat);
            var path = type == null ? WinPath.ofSpecialEnding(result.endReason()) : WinPath.valueOf(type);
            if (path != null) {
                paths.put(seat, path);
            }
        });
        var conditions = new HashMap<Integer, Set<WinPath>>();
        result.winnerSeats().forEach(seat -> {
            var listed = result.winConditions().get(seat);
            if (listed != null) {
                conditions.put(seat, listed.stream().map(WinPath::valueOf).collect(Collectors.toSet()));
            }
        });
        return new CaseOutcome(
                result.endReason(),
                Set.copyOf(result.winnerSeats()),
                scores,
                result.eras(),
                result.rounds(),
                result.decisions(),
                paths,
                conditions,
                result.finalScores().stream().anyMatch(score -> score.matchPoints() != null));
    }

    private GameRecord gameRecord(AnalyzedCase analyzedCase, CaseEvidence evidence) {
        var seatByFaction = new EnumMap<Faction, Integer>(Faction.class);
        for (var seat = 0; seat < analyzedCase.seatFactions().size(); seat++) {
            seatByFaction.put(analyzedCase.seatFactions().get(seat), seat);
        }
        var seatByPlayer = new HashMap<UUID, Integer>();
        evidence.events().stream()
                .filter(event -> SessionEvents.FACTION_ASSIGNED_EVENT_TYPE.equals(event.eventType()))
                .map(event -> read(event, FactionAssignedPayload.class))
                .forEach(assigned -> Optional.ofNullable(seatByFaction.get(
                                Faction.valueOf(assigned.faction().name())))
                        .ifPresent(seat -> seatByPlayer.put(assigned.playerId(), seat)));
        var events = new ArrayList<GameEvent>();
        var totals = new HashMap<Integer, Map<Integer, Integer>>();
        evidence.events().stream()
                .flatMap(event -> gameEvents(event, seatByPlayer))
                .forEach(event -> {
                    if (event instanceof GameEvent.MarksBanked(int seat, int era, int total)) {
                        var previous = totals.computeIfAbsent(era, ignored -> new HashMap<>())
                                .putIfAbsent(seat, total);
                        if (previous != null) {
                            if (previous != total) {
                                throw new IllegalStateException(
                                        "Conflicting objective totals for the same seat and era");
                            }
                            return;
                        }
                    }
                    events.add(event);
                });
        return new GameRecord(events, observations(evidence.steps()), submissions(evidence.steps()));
    }

    private Stream<GameEvent> gameEvents(ObservedEvent event, Map<UUID, Integer> seats) {
        return switch (event.eventType()) {
            case SessionEvents.HAND_DEALT_EVENT_TYPE -> {
                var dealt = read(event, HandDealtPayload.class);
                yield seated(
                        seats,
                        dealt.playerId(),
                        seat -> new GameEvent.HandDealt(
                                seat,
                                dealt.eraNumber(),
                                dealt.cards().stream()
                                        .map(card -> key(
                                                card.cardType().name(),
                                                card.grade().name()))
                                        .toList()));
            }
            case SessionEvents.HAND_SELECTED_EVENT_TYPE -> {
                var kept = read(event, HandSelectedPayload.class);
                yield seated(
                        seats,
                        kept.playerId(),
                        seat -> new GameEvent.HandKept(
                                seat,
                                kept.eraNumber(),
                                kept.cards().stream()
                                        .map(card -> new GameEvent.Card(
                                                card.cardInstanceId(),
                                                key(
                                                        card.cardType().name(),
                                                        card.grade().name())))
                                        .toList()));
            }
            case ActionEvents.ACTION_ROUND_STARTED_EVENT_TYPE -> {
                var started = read(event, ActionRoundStartedPayload.class);
                yield Stream.of(new GameEvent.ActionRoundStarted(started.eraNumber(), started.roundNumber()));
            }
            case ActionEvents.PARADOX_RESOLUTION_CARDS_OFFERED_EVENT_TYPE -> {
                var offered = read(event, ParadoxResolutionCardsOfferedPayload.class);
                yield seated(
                        seats,
                        offered.playerId(),
                        seat -> new GameEvent.ReactiveCardsOffered(
                                seat,
                                offered.eraNumber(),
                                offered.cards().stream()
                                        .map(card -> key(
                                                card.cardType().name(),
                                                card.grade().name()))
                                        .toList()));
            }
            case ActionEvents.PARADOX_RESOLUTION_CARD_PLAYED_EVENT_TYPE -> {
                var played = read(event, ParadoxResolutionCardPlayedPayload.class);
                yield seated(
                        seats,
                        played.playerId(),
                        seat -> new GameEvent.ReactiveCardPlayed(
                                seat,
                                played.eraNumber(),
                                key(played.cardType().name(), played.grade().name())));
            }
            case TimelineEvents.SPECIAL_REJECTED_EVENT_TYPE -> {
                var rejected = read(event, SpecialRejectedPayload.class);
                yield seated(
                        seats,
                        rejected.playerId(),
                        seat -> new GameEvent.SpecialRejected(
                                seat,
                                rejected.eraNumber(),
                                SpecialAction.valueOf(rejected.specialAction().name())));
            }
            case ActionEvents.DECLARATION_OPTIONS_OFFERED_EVENT_TYPE -> {
                var offered = read(event, DeclarationOptionsOfferedPayload.class);
                yield seated(
                        seats, offered.playerId(), seat -> new GameEvent.DeclarationOffered(seat, offered.eraNumber()));
            }
            case ActionEvents.ACTIVIST_DECLARATION_RECORDED_EVENT_TYPE -> {
                var declared = read(event, ActivistDeclarationRecordedPayload.class);
                yield seated(
                        seats,
                        declared.playerId(),
                        seat -> new GameEvent.DeclarationRecorded(
                                seat,
                                declared.eraNumber(),
                                SpecialAction.valueOf(declared.mode().name())));
            }
            case ScoringEvents.OBJECTIVE_MARKS_BANKED_EVENT_TYPE -> {
                var banked = read(event, ObjectiveMarksBankedPayload.class);
                yield banked.marks().stream()
                        .flatMap(mark -> seated(
                                seats,
                                mark.playerId(),
                                seat -> new GameEvent.MarksBanked(seat, banked.eraNumber(), mark.total())));
            }
            case TimelineEvents.PARADOX_DETECTED_EVENT_TYPE -> {
                var detected = read(event, ParadoxDetectedPayload.class);
                yield Stream.of(new GameEvent.ParadoxesDetected(
                        detected.eraNumber(),
                        detected.paradoxes().stream()
                                .map(paradox -> new GameEvent.Finding(
                                        paradox.paradoxId(),
                                        ParadoxType.valueOf(paradox.type().name())))
                                .toList()));
            }
            case TimelineEvents.PARADOX_RESOLVED_EVENT_TYPE ->
                Stream.of(new GameEvent.ParadoxResolved(
                        read(event, ParadoxResolvedPayload.class).paradoxId()));
            case TimelineEvents.PARADOX_CASCADED_EVENT_TYPE -> {
                var cascaded = read(event, ParadoxCascadedPayload.class);
                yield Stream.of(
                        new GameEvent.ParadoxCascaded(List.copyOf(cascaded.paradoxIds()), cascaded.affectedEventId()));
            }
            default -> historicalEvents(event, seats);
        };
    }

    // Only retained runs contain these payloads. The observer excludes them from new captures.
    private Stream<GameEvent> historicalEvents(ObservedEvent event, Map<UUID, Integer> seats) {
        return switch (event.eventType()) {
            case "CardPlayed" -> {
                var card = read(event, HistoricalCard.class);
                yield seated(
                        seats,
                        card.playerId(),
                        seat -> new GameEvent.CardPlayed(
                                seat,
                                card.eraNumber(),
                                card.roundNumber(),
                                card.cardInstanceId(),
                                key(card.cardType(), card.grade())));
            }
            case "SpecialActionPlayed" -> {
                var special = read(event, HistoricalSpecial.class);
                yield seated(
                        seats,
                        special.playerId(),
                        seat -> new GameEvent.SpecialPlayed(
                                seat, special.eraNumber(), special.specialAction(), special.targetOutcomeId() != null));
            }
            case "ScoresUpdated" -> {
                var scores = read(event, HistoricalScores.class);
                yield scores.updates().stream()
                        .flatMap(update -> seated(
                                seats,
                                update.playerId(),
                                seat -> new GameEvent.ScoreRecorded(
                                        seat,
                                        scores.eraNumber(),
                                        update.reason(),
                                        update.pointsDelta(),
                                        update.suppressedBy())));
            }
            default -> Stream.empty();
        };
    }

    private static List<GameRecord.RoundObservation> observations(List<StepRecord> steps) {
        var observations = new ArrayList<GameRecord.RoundObservation>();
        var seen = new HashSet<WindowSeat>();
        for (var step : steps) {
            if (step.observation().window() instanceof DecisionWindow.ActionRound round
                    && seen.add(new WindowSeat(step.seatIndex(), step.window()))) {
                var held = round.hand().stream()
                        .map(card -> new GameRecord.HeldCard(
                                card.card().cardInstanceId(),
                                new CardKey(card.card().type(), card.card().grade()),
                                card.playable()))
                        .toList();
                observations.add(new GameRecord.RoundObservation(step.seatIndex(), round.era(), round.round(), held));
            }
        }
        return observations;
    }

    private static List<GameRecord.SpecialSubmission> submissions(List<StepRecord> steps) {
        return steps.stream()
                .filter(step -> step.outcome() == StepOutcome.ACCEPTED || step.outcome() == StepOutcome.REJECTED)
                .flatMap(step -> {
                    var decision =
                            step.decision() instanceof Candidate.RoundPlan plan ? plan.special() : step.decision();
                    if (decision instanceof Candidate.PlaySpecial special) {
                        return Stream.of(new GameRecord.SpecialSubmission(
                                step.seatIndex(), special.action(), step.outcome() == StepOutcome.REJECTED));
                    }
                    return Stream.empty();
                })
                .toList();
    }

    private record HistoricalCard(
            UUID playerId, int eraNumber, int roundNumber, UUID cardInstanceId, String cardType, String grade) {}

    private record HistoricalSpecial(UUID playerId, int eraNumber, SpecialAction specialAction, UUID targetOutcomeId) {}

    private record HistoricalScores(int eraNumber, List<HistoricalUpdate> updates) {}

    private record HistoricalUpdate(UUID playerId, String reason, int pointsDelta, String suppressedBy) {}

    private record WindowSeat(int seatIndex, WindowRef window) {}

    private static Stream<GameEvent> seated(Map<UUID, Integer> seats, UUID playerId, IntFunction<GameEvent> event) {
        var seat = seats.get(playerId);
        return seat == null ? Stream.empty() : Stream.of(event.apply(seat));
    }

    private static CardKey key(String type, String grade) {
        return new CardKey(CardType.valueOf(type), CardGrade.valueOf(grade));
    }

    private <T> T read(ObservedEvent event, Class<T> type) {
        return json.read(event.payload(), type);
    }

    /** Event types of the session events contract, usable as switch labels. */
    private static final class SessionEvents {

        static final String FACTION_ASSIGNED_EVENT_TYPE =
                io.github.temporalrift.asyncapi.sessionevents.GeneratedChannelContract.FACTION_ASSIGNED_EVENT_TYPE;
        static final String HAND_DEALT_EVENT_TYPE =
                io.github.temporalrift.asyncapi.sessionevents.GeneratedChannelContract.HAND_DEALT_EVENT_TYPE;
        static final String HAND_SELECTED_EVENT_TYPE =
                io.github.temporalrift.asyncapi.sessionevents.GeneratedChannelContract.HAND_SELECTED_EVENT_TYPE;

        private SessionEvents() {}
    }

    /** Event types of the action events contract, usable as switch labels. */
    private static final class ActionEvents {

        static final String ACTION_ROUND_STARTED_EVENT_TYPE = GeneratedChannelContract.ACTION_ROUND_STARTED_EVENT_TYPE;
        static final String ACTIVIST_DECLARATION_RECORDED_EVENT_TYPE = io.github.temporalrift.asyncapi.actionevents
                .GeneratedChannelContract.ACTIVIST_DECLARATION_RECORDED_EVENT_TYPE;
        static final String DECLARATION_OPTIONS_OFFERED_EVENT_TYPE = io.github.temporalrift.asyncapi.actionevents
                .GeneratedChannelContract.DECLARATION_OPTIONS_OFFERED_EVENT_TYPE;
        static final String PARADOX_RESOLUTION_CARDS_OFFERED_EVENT_TYPE = io.github.temporalrift.asyncapi.actionevents
                .GeneratedChannelContract.PARADOX_RESOLUTION_CARDS_OFFERED_EVENT_TYPE;
        static final String PARADOX_RESOLUTION_CARD_PLAYED_EVENT_TYPE = io.github.temporalrift.asyncapi.actionevents
                .GeneratedChannelContract.PARADOX_RESOLUTION_CARD_PLAYED_EVENT_TYPE;

        private ActionEvents() {}
    }

    /** Event types of the scoring events contract, usable as switch labels. */
    private static final class ScoringEvents {

        static final String OBJECTIVE_MARKS_BANKED_EVENT_TYPE =
                io.github.temporalrift.asyncapi.scoringevents.GeneratedChannelContract
                        .OBJECTIVE_MARKS_BANKED_EVENT_TYPE;

        private ScoringEvents() {}
    }

    /** Event types of the timeline events contract, usable as switch labels. */
    private static final class TimelineEvents {

        static final String PARADOX_CASCADED_EVENT_TYPE =
                io.github.temporalrift.asyncapi.timelineevents.GeneratedChannelContract.PARADOX_CASCADED_EVENT_TYPE;
        static final String PARADOX_DETECTED_EVENT_TYPE =
                io.github.temporalrift.asyncapi.timelineevents.GeneratedChannelContract.PARADOX_DETECTED_EVENT_TYPE;
        static final String PARADOX_RESOLVED_EVENT_TYPE =
                io.github.temporalrift.asyncapi.timelineevents.GeneratedChannelContract.PARADOX_RESOLVED_EVENT_TYPE;
        static final String SPECIAL_REJECTED_EVENT_TYPE =
                io.github.temporalrift.asyncapi.timelineevents.GeneratedChannelContract.SPECIAL_REJECTED_EVENT_TYPE;

        private TimelineEvents() {}
    }
}
