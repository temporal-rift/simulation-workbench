package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.ActionSummary;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.ChainState;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.MySubmission;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.OpenParadox;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.PlayerGameStateResponse;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.PlayerInGame;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.PublicDeclaration;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.RoundSummary;
import io.github.temporalrift.workbench.policy.domain.observation.Band;
import io.github.temporalrift.workbench.policy.domain.observation.Board;
import io.github.temporalrift.workbench.policy.domain.observation.CardCategory;
import io.github.temporalrift.workbench.policy.domain.observation.DeclarationMode;
import io.github.temporalrift.workbench.policy.domain.observation.PublicBand;
import io.github.temporalrift.workbench.shared.game.CardGrade;
import io.github.temporalrift.workbench.shared.game.CardType;
import io.github.temporalrift.workbench.shared.game.SpecialAction;
import io.github.temporalrift.workbench.shared.window.WindowKind;

/**
 * Reads a seat's board facts from its own projection response. Only facts settled before the observed window opens
 * are read: the projection already scopes bands and declarations to the open era, own submissions are filtered to
 * it here, and scores, timers and revisions are never read.
 */
final class BoardMapper {

    private BoardMapper() {}

    /** The current era's public band of each outcome that has one. */
    static Map<UUID, PublicBand> bands(PlayerGameStateResponse state) {
        var bands = new HashMap<UUID, PublicBand>();
        for (var event : state.getPublicBands()) {
            for (var outcome : event.getOutcomes()) {
                bands.put(
                        outcome.getOutcomeId(),
                        new PublicBand(Band.valueOf(outcome.getBand().name()), event.getObservedInRound()));
            }
        }
        return bands;
    }

    static Board board(PlayerGameStateResponse state, UUID playerId) {
        return new Board(
                state.getDeclarations().stream()
                        .filter(declaration -> Objects.equals(declaration.getEraNumber(), state.getEraNumber()))
                        .map(BoardMapper::declaration)
                        .toList(),
                summary(state.getLastRoundSummary()),
                ownSubmissions(state),
                connection(state),
                state.getPhaseContext() == null
                        ? List.of()
                        : state.getPhaseContext().getParadoxes().stream()
                                .map(BoardMapper::paradox)
                                .toList(),
                ids(state.getCascadedEventIds()),
                null,
                marks(state, playerId));
    }

    /** A projected id set as a list in id order, so an observation does not depend on set iteration order. */
    private static List<UUID> ids(Set<UUID> ids) {
        return ids == null ? List.of() : ids.stream().sorted().toList();
    }

    private static Board.ObjectiveMarks marks(PlayerGameStateResponse state, UUID playerId) {
        return new Board.ObjectiveMarks(
                state.getMyObjectiveMarks(),
                state.getPlayers().stream()
                        .filter(player -> !player.getPlayerId().equals(playerId))
                        .map(PlayerInGame::getObjectiveMarks)
                        .toList());
    }

    private static Board.PublicDeclaration declaration(PublicDeclaration declaration) {
        return new Board.PublicDeclaration(
                declaration.getPlayerId(),
                DeclarationMode.valueOf(declaration.getMode().name()),
                declaration.getTargetEventId(),
                declaration.getTargetOutcomeId());
    }

    private static Board.RoundSummary summary(RoundSummary summary) {
        if (summary == null) {
            return null;
        }
        return new Board.RoundSummary(
                summary.getRoundNumber(),
                summary.getActionSummaries().stream().map(BoardMapper::action).toList());
    }

    private static Board.ActionSummary action(ActionSummary action) {
        return new Board.ActionSummary(
                action.getPlayerId(),
                action.getActionCategory() == null
                        ? null
                        : CardCategory.valueOf(action.getActionCategory().name()),
                action.getActionFamily() == null
                        ? null
                        : Board.ActionFamily.valueOf(action.getActionFamily().name()),
                Boolean.TRUE.equals(action.getSkipped()));
    }

    private static List<Board.OwnSubmission> ownSubmissions(PlayerGameStateResponse state) {
        var own = new ArrayList<Board.OwnSubmission>();
        var writing = state.getMyWriting();
        // Read exposes the actor's current writing without the round in which it was accepted.
        if (writing != null) {
            own.add(new Board.OwnSubmission(
                    WindowKind.ACTION_ROUND,
                    null,
                    null,
                    null,
                    SpecialAction.FORESIGHT,
                    writing.getEventId(),
                    writing.getOutcomeId(),
                    null,
                    List.of(),
                    List.of()));
        }
        state.getMySubmissions().stream()
                .filter(submission -> Objects.equals(submission.getEraNumber(), state.getEraNumber())
                        && submission.getStatus() == MySubmission.StatusEnum.ACCEPTED)
                .map(BoardMapper::ownSubmission)
                .forEach(own::add);
        return List.copyOf(own);
    }

    private static Board.OwnSubmission ownSubmission(MySubmission submission) {
        var card = submission.getCard();
        var targets = submission.getTargets();
        return new Board.OwnSubmission(
                window(submission),
                null,
                card == null ? null : CardType.valueOf(card.getCardType().name()),
                card == null ? null : CardGrade.valueOf(card.getGrade().name()),
                null,
                targets == null ? null : targets.getTargetEventId(),
                targets == null ? null : targets.getTargetOutcomeId(),
                null,
                List.of(),
                List.of());
    }

    private static WindowKind window(MySubmission submission) {
        return switch (submission.getWindow()) {
            case HAND_SELECTION -> WindowKind.HAND_SELECTION;
            case DECLARATION -> WindowKind.DECLARATION;
            case PARADOX_RESOLUTION -> WindowKind.PARADOX_RESOLUTION;
        };
    }

    private static Board.ChainView connection(PlayerGameStateResponse state) {
        var connection = state.getWeaverConnection();
        if (connection == null) {
            return chain(state.getChain());
        }
        var pending = connection.getPendingLink();
        var events = connection.getActiveLinks().stream()
                .map(link -> link.getEventId())
                .toList();
        return new Board.ChainView(
                Board.ChainStatus.ACTIVE,
                events.size(),
                pending == null ? null : new Board.PendingLink(pending.getEventId(), pending.getOutcomeId()),
                events);
    }

    private static Board.ChainView chain(ChainState chain) {
        if (chain == null) {
            return null;
        }
        var pending = chain.getPendingLink() == null
                ? null
                : new Board.PendingLink(
                        chain.getPendingLink().getEventId(),
                        chain.getPendingLink().getOutcomeId());
        return new Board.ChainView(
                Board.ChainStatus.valueOf(chain.getStatus().name()),
                chain.getLength(),
                pending,
                ids(chain.getConfirmedEventIds()));
    }

    private static Board.OpenParadox paradox(OpenParadox paradox) {
        return new Board.OpenParadox(
                Board.ParadoxKind.valueOf(paradox.getType().name()),
                paradox.getAffectedEventId(),
                paradox.getAffectedOutcomeIds());
    }
}
