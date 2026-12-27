package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.HandCard;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.MySubmission;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.PlayerGameStateResponse;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.projection.model.SubmissionChoice;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow;
import io.github.temporalrift.workbench.policy.domain.observation.DeclarationMode;
import io.github.temporalrift.workbench.shared.window.WindowKind;
import io.github.temporalrift.workbench.shared.window.WindowRef;

/**
 * Reads what the service has accepted from a seat in the window it owes, using only that participant's
 * own projection response. This is the recovery source for a command whose acknowledgement was lost.
 */
final class AcceptedState {

    private AcceptedState() {}

    /** The seat's accepted submission for the observed window, if the state holds one. */
    static Optional<Candidate> accepted(
            DecisionWindow window, int round, UUID playerId, PlayerGameStateResponse state) {
        return switch (window) {
            case DecisionWindow.HandSelection w -> hand(state, w.era());
            case DecisionWindow.Declaration w -> declaration(state, w.era(), playerId);
            case DecisionWindow.ActionRound _ -> Optional.empty();
            case DecisionWindow.ParadoxResolution w -> paradox(state, w.era());
            case DecisionWindow.TerminalReadiness _ -> Optional.empty();
        };
    }

    private static Optional<Candidate> hand(PlayerGameStateResponse state, int era) {
        return submission(state, WindowRef.of(WindowKind.HAND_SELECTION, era)).map(_ -> {
            List<UUID> kept = state.getMyHand().stream()
                    .map(HandCard::getCardInstanceId)
                    .sorted(Comparator.comparing(UUID::toString))
                    .toList();
            return new Candidate.KeepHand(kept);
        });
    }

    private static Optional<Candidate> declaration(PlayerGameStateResponse state, int era, UUID playerId) {
        return submission(state, WindowRef.of(WindowKind.DECLARATION, era))
                .map(_ -> state.getDeclarations().stream()
                        .filter(declaration ->
                                declaration.getPlayerId().equals(playerId) && declaration.getEraNumber() == era)
                        .findFirst()
                        .<Candidate>map(declaration -> new Candidate.Declare(
                                DeclarationMode.valueOf(declaration.getMode().name()),
                                declaration.getTargetEventId(),
                                declaration.getTargetOutcomeId()))
                        .orElseGet(Candidate.Decline::new));
    }

    private static Optional<Candidate> paradox(PlayerGameStateResponse state, int era) {
        return submission(state, WindowRef.of(WindowKind.PARADOX_RESOLUTION, era))
                .map(entry -> {
                    if (entry.getChoice() != SubmissionChoice.CARD) {
                        return new Candidate.PassParadox();
                    }
                    var targets = entry.getTargets();
                    return new Candidate.PlayParadoxCard(
                            entry.getCard().getCardInstanceId(),
                            new Target.EventOutcome(targets.getTargetEventId(), targets.getTargetOutcomeId()));
                });
    }

    private static Optional<MySubmission> submission(PlayerGameStateResponse state, WindowRef window) {
        return Submissions.find(state.getMySubmissions(), window);
    }
}
