package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import io.github.temporalrift.workbench.execution.domain.run.AttemptFailedException;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.ActiveEvent;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.DealtHandCard;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.ForesightMode;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.MySubmission;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.PlayerGameStateResponse;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.PlayerInGame;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.RevealedIntel;
import io.github.temporalrift.workbench.policy.domain.observation.DealtCard;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow;
import io.github.temporalrift.workbench.policy.domain.observation.DeclarationMode;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.EventView;
import io.github.temporalrift.workbench.policy.domain.observation.HandCard;
import io.github.temporalrift.workbench.policy.domain.observation.OutcomeView;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableCard;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial.ReservationOption;
import io.github.temporalrift.workbench.policy.domain.observation.TableRules;
import io.github.temporalrift.workbench.shared.execution.FailureCode;
import io.github.temporalrift.workbench.shared.game.CardGrade;
import io.github.temporalrift.workbench.shared.game.CardType;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.game.SpecialAction;
import io.github.temporalrift.workbench.shared.window.WindowKind;
import io.github.temporalrift.workbench.shared.window.WindowRef;

/**
 * Builds a seat's entitled observation from that participant's own projection response only. The
 * response is already participant-scoped by the service; nothing from observers, other seats' responses
 * or execution control is consulted.
 */
final class ObservationMapper {

    private ObservationMapper() {}

    /** A decision the seat currently owes, with the coordinates its submission is addressed to. */
    record Owed(EntitledObservation observation, int era, int round) {}

    /** The decision the seat owes in this state, if any, carrying the rules of the table it plays at. */
    static Optional<Owed> owed(int seatIndex, UUID playerId, PlayerGameStateResponse state, TableRules rules) {
        return owed(seatIndex, playerId, state)
                .map(found -> new Owed(found.observation().withRules(rules), found.era(), found.round()));
    }

    /** The observation of a finished game, carrying the rules of the table it was played at. */
    static EntitledObservation terminal(int seatIndex, UUID playerId, PlayerGameStateResponse state, TableRules rules) {
        return terminal(seatIndex, playerId, state).withRules(rules);
    }

    /**
     * The decision the seat owes in this state, if any. At most one window is open for a seat at a time:
     * hand selection, then the declaration window, then the action rounds and paradox resolution.
     */
    static Optional<Owed> owed(int seatIndex, UUID playerId, PlayerGameStateResponse state) {
        var era = state.getEraNumber();
        var submissions = state.getMySubmissions();
        if (state.getPendingHandSelection() != null
                && !submitted(submissions, WindowRef.of(WindowKind.HAND_SELECTION, era))) {
            return Optional.of(handSelection(seatIndex, playerId, state));
        }
        var context = state.getPhaseContext();
        if (context == null) {
            return Optional.empty();
        }
        if (Boolean.TRUE.equals(context.getDeclarationOpen())
                && !state.getMyEligibleDeclarationModes().isEmpty()
                && !submitted(submissions, WindowRef.of(WindowKind.DECLARATION, era))) {
            return Optional.of(declaration(seatIndex, playerId, state));
        }
        var round = state.getRoundNumber();
        if (round != null
                && state.getPhase() != null
                && state.getPhase().name().equals("ACTION_ROUND_" + round)
                && state.getReadyPlayerIds() != null
                && state.getMyRoundPlan() != null
                && state.getMyRoundPlan().getPlanId() == null
                && !state.getReadyPlayerIds().contains(playerId)) {
            return Optional.of(actionRound(seatIndex, playerId, state, round));
        }
        if (Boolean.TRUE.equals(context.getParadoxOpen())
                && !submitted(submissions, WindowRef.of(WindowKind.PARADOX_RESOLUTION, era))) {
            return Optional.of(paradox(seatIndex, playerId, state));
        }
        return Optional.empty();
    }

    /** The terminal-readiness observation of an ended game. */
    static EntitledObservation terminal(int seatIndex, UUID playerId, PlayerGameStateResponse state) {
        return observation(
                seatIndex,
                playerId,
                state,
                new DecisionWindow.TerminalReadiness(state.getEraNumber()),
                state.getActiveEvents());
    }

    private static Owed handSelection(int seatIndex, UUID playerId, PlayerGameStateResponse state) {
        var pending = state.getPendingHandSelection();
        var keep = pending.getRequiredSelectionCount();
        var cards = pending.getCards();
        if (keep == null
                || keep < 4
                || keep > 6
                || cards == null
                || cards.size() < 5
                || cards.size() > 9
                || keep > cards.size()
                || cards.stream().anyMatch(card -> card == null || card.getCardInstanceId() == null)
                || cards.stream()
                                .map(DealtHandCard::getCardInstanceId)
                                .distinct()
                                .count()
                        != cards.size()) {
            throw new AttemptFailedException(FailureCode.CONFIGURATION_DRIFT, "Invalid pending hand selection");
        }
        var deal = cards.stream()
                .map(card -> dealt(
                        card.getCardInstanceId(),
                        card.getCardType().name(),
                        card.getGrade().name()))
                .toList();
        var window = new DecisionWindow.HandSelection(state.getEraNumber(), deal, keep);
        return new Owed(
                observation(seatIndex, playerId, state, window, state.getActiveEvents()), state.getEraNumber(), 0);
    }

    private static Owed declaration(int seatIndex, UUID playerId, PlayerGameStateResponse state) {
        var modes = state.getMyEligibleDeclarationModes().stream()
                .map(mode -> DeclarationMode.valueOf(mode.name()))
                .sorted()
                .toList();
        var window = new DecisionWindow.Declaration(state.getEraNumber(), modes);
        return new Owed(
                observation(seatIndex, playerId, state, window, state.getActiveEvents()), state.getEraNumber(), 0);
    }

    private static Owed actionRound(int seatIndex, UUID playerId, PlayerGameStateResponse state, int round) {
        var hand = new ArrayList<HandCard>();
        var cards = new ArrayList<PlayableCard>();
        for (var card : state.getMyHand()) {
            var dealt = dealt(
                    card.getCardInstanceId(),
                    card.getCardType().name(),
                    card.getGrade().name());
            var playable = Boolean.TRUE.equals(state.getMyRoundPlan().getCardAvailable())
                    && Boolean.TRUE.equals(card.getIsPlayableThisRound());
            hand.add(new HandCard(dealt, playable));
            if (playable) {
                cards.add(new PlayableCard(
                        dealt,
                        CardRules.shape(dealt.type()),
                        CardRules.targetCount(
                                dealt.type(),
                                dealt.grade(),
                                state.getActiveEvents().size())));
            }
        }
        var window = new DecisionWindow.ActionRound(state.getEraNumber(), round, hand, cards, specials(state, round));
        return new Owed(
                observation(seatIndex, playerId, state, window, state.getActiveEvents()), state.getEraNumber(), round);
    }

    private static Set<SpecialAction> exhaustedActions(PlayerGameStateResponse state) {
        var exhausted = EnumSet.noneOf(SpecialAction.class);
        for (var budget : state.getMySpecialBudgets()) {
            if (budget.getRemainingUsesThisEra() == 0 || budget.getRemainingUsesThisGame() == 0) {
                exhausted.add(SpecialAction.valueOf(budget.getSpecialAction().name()));
            }
        }
        return exhausted;
    }

    private static List<PlayableSpecial> specials(PlayerGameStateResponse state, int round) {
        var plan = state.getMyRoundPlan();
        if (!Boolean.TRUE.equals(plan.getSpecialAvailable()) || plan.getDeclaration() != null) {
            return List.of();
        }
        var jammedUntil = state.getMyJammedUntilRound();
        if (jammedUntil != null && round <= jammedUntil) {
            return List.of();
        }
        var exhausted = exhaustedActions(state);
        var reasons = unavailableReasons(state);
        var forecast = forecast(state, round);
        if (forecast != null) {
            exhausted.remove(SpecialAction.FORESIGHT);
            reasons.remove(SpecialAction.FORESIGHT);
        } else if (state.getMyWriting() != null) {
            exhausted.add(SpecialAction.FORESIGHT);
        }
        var specials = new ArrayList<PlayableSpecial>();
        for (var special : state.getMySpecialActions()) {
            var action = SpecialAction.valueOf(special.name());
            if (!CardRules.isDeclarationOnly(action) && !exhausted.contains(action)) {
                specials.add(new PlayableSpecial(
                        action,
                        CardRules.shape(action),
                        reasons.get(action),
                        action == SpecialAction.FORESIGHT ? forecast : null));
            }
        }
        return specials;
    }

    /** Only modes offered to this seat may be used. Reservation indices follow the preview order. */
    private static PlayableSpecial.Forecast forecast(PlayerGameStateResponse state, int round) {
        if (state.getMyFaction() == null
                || !Faction.PROPHETS.name().equals(state.getMyFaction().name())) {
            return null;
        }
        var modes = state.getMySpecialAvailability().stream()
                .filter(a -> a.getSpecialAction().name().equals("FORESIGHT")
                        && Boolean.TRUE.equals(a.getIsAvailableThisRound()))
                .filter(a -> a.getForesightModes() != null)
                .flatMap(a -> a.getForesightModes().stream())
                .toList();
        boolean unwritten = state.getMyWriting() == null;
        boolean preview = round == 1 && unwritten && modes.contains(ForesightMode.WRITE_AND_PREVIEW);
        boolean previewOnly = round == 1 && modes.contains(ForesightMode.PREVIEW_ONLY);
        boolean write = unwritten && modes.contains(ForesightMode.WRITE);
        var options = round == 2 && modes.contains(ForesightMode.RESERVE)
                ? reservations(state)
                : List.<ReservationOption>of();
        return preview || previewOnly || !options.isEmpty()
                ? new PlayableSpecial.Forecast(preview, previewOnly, write, options)
                : null;
    }

    private static List<ReservationOption> reservations(PlayerGameStateResponse state) {
        var preview = state.getMyForesightPreview();
        if (preview == null || preview.getNextEraNumber() != state.getEraNumber() + 1) {
            return List.of();
        }
        var options = new ArrayList<ReservationOption>();
        for (var event : preview.getRevealedEvents()) {
            for (int i = 0; i < event.getOutcomes().size(); i++) {
                int weight = event.getOutcomes().get(i).getInitialProbability();
                options.add(new ReservationOption(event.getCatalogEventId(), i, weight));
            }
        }
        return options;
    }

    private static Map<SpecialAction, String> unavailableReasons(PlayerGameStateResponse state) {
        var reasons = new EnumMap<SpecialAction, String>(SpecialAction.class);
        for (var availability : state.getMySpecialAvailability()) {
            var reason = availability.getUnavailableReason();
            var action = SpecialAction.valueOf(availability.getSpecialAction().name());
            if (!Boolean.TRUE.equals(availability.getIsAvailableThisRound())) {
                reasons.put(action, reason == null ? "UNAVAILABLE" : reason.name());
            } else if (action == SpecialAction.FORESIGHT
                    && (availability.getForesightModes() == null
                            || !availability.getForesightModes().contains(ForesightMode.WRITE))) {
                reasons.put(action, "WRITE_UNAVAILABLE");
            }
        }
        return reasons;
    }

    private static Owed paradox(int seatIndex, UUID playerId, PlayerGameStateResponse state) {
        var offer = state.getMyEligibleResolutionCards().stream()
                .map(card -> dealt(
                        card.getCardInstanceId(),
                        card.getCardType().name(),
                        card.getGrade().name()))
                .toList();
        var affected = state.getPhaseContext().getAffectedEventIds();
        var events = state.getActiveEvents().stream()
                .filter(event -> affected.isEmpty() || affected.contains(event.getEventId()))
                .toList();
        var window = new DecisionWindow.ParadoxResolution(state.getEraNumber(), offer);
        return new Owed(observation(seatIndex, playerId, state, window, events), state.getEraNumber(), 0);
    }

    private static EntitledObservation observation(
            int seatIndex,
            UUID playerId,
            PlayerGameStateResponse state,
            DecisionWindow window,
            List<ActiveEvent> activeEvents) {
        if (state.getMyFaction() == null) {
            throw new AttemptFailedException(
                    FailureCode.CONFIGURATION_DRIFT, "Seat " + seatIndex + " has no faction in the game state");
        }
        var scanned = scannedWeights(state.getMyRevealedIntel());
        var bands = BoardMapper.bands(state);
        var connection = state.getWeaverConnection();
        var matches = connection == null ? Set.<UUID>of() : connection.getOpeningMatchingEventIds();
        var events = activeEvents.stream()
                .map(event -> new EventView(
                        event.getEventId(),
                        event.getOutcomes().stream()
                                .filter(outcome -> !Boolean.FALSE.equals(outcome.getOpeningEligible()))
                                .map(outcome -> new OutcomeView(
                                        outcome.getOutcomeId(),
                                        outcome.getOpeningWeight() == null
                                                ? outcome.getInitialProbability()
                                                : outcome.getOpeningWeight(),
                                        scanned.get(outcome.getOutcomeId()),
                                        bands.get(outcome.getOutcomeId())))
                                .toList(),
                        event.getCarryOverState() == ActiveEvent.CarryOverStateEnum.STALLED,
                        matches.contains(event.getEventId())))
                .toList();
        var others = state.getPlayers().stream()
                .map(PlayerInGame::getPlayerId)
                .filter(id -> !id.equals(playerId))
                .toList();
        return new EntitledObservation(
                seatIndex,
                Faction.valueOf(state.getMyFaction().name()),
                events,
                others,
                window,
                BoardMapper.board(state, playerId));
    }

    /** The exact weights this participant bought itself; the most recent observation of an outcome wins. */
    private static Map<UUID, Integer> scannedWeights(List<RevealedIntel> intel) {
        var weights = new HashMap<UUID, Integer>();
        var observedIn = new HashMap<UUID, Integer>();
        for (var entry : intel) {
            if (entry.getKind() != RevealedIntel.KindEnum.PROBABILITY) {
                continue;
            }
            for (var outcome : entry.getOutcomes()) {
                var seen = observedIn.getOrDefault(outcome.getOutcomeId(), -1);
                if (entry.getObservedInRound() >= seen) {
                    observedIn.put(outcome.getOutcomeId(), entry.getObservedInRound());
                    weights.put(outcome.getOutcomeId(), outcome.getProbability());
                }
            }
        }
        return weights;
    }

    private static DealtCard dealt(UUID cardInstanceId, String type, String grade) {
        var cardType = CardType.valueOf(type);
        return new DealtCard(cardInstanceId, cardType, CardGrade.valueOf(grade), CardRules.category(cardType));
    }

    private static boolean submitted(List<MySubmission> submissions, WindowRef window) {
        return Submissions.exists(submissions, window);
    }
}
