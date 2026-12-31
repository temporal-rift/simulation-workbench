package io.github.temporalrift.workbench.execution.application.command;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import io.github.temporalrift.workbench.execution.domain.evidence.StepRecord;
import io.github.temporalrift.workbench.execution.domain.reproduction.Divergence;
import io.github.temporalrift.workbench.execution.domain.run.CaseResult;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow.ActionRound;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial.Forecast;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial.ReservationOption;

/**
 * Finds the first place a reproduction differs from the saved case. Only accepted commands take part:
 * rejected and unacknowledged attempts are transport history that does not change what the game
 * accepted. Steps are compared in the order the seats sent them, then the authoritative ending.
 */
final class DivergenceFinder {

    private DivergenceFinder() {}

    static Optional<Divergence> first(
            List<StepRecord> original, List<StepRecord> reproduced, CaseResult expected, CaseResult actual) {
        var saved = original.stream().filter(StepRecord::isAccepted).toList();
        var again = reproduced.stream().filter(StepRecord::isAccepted).toList();
        var shared = Math.min(saved.size(), again.size());
        for (var i = 0; i < shared; i++) {
            var divergence = compare(saved.get(i), again.get(i));
            if (divergence.isPresent()) {
                return divergence;
            }
        }
        if (saved.size() > shared) {
            return Optional.of(new Divergence.MissingStep(saved.get(shared).step(), summary(saved.get(shared))));
        }
        if (again.size() > shared) {
            return Optional.of(new Divergence.UnexpectedStep(again.get(shared).step(), summary(again.get(shared))));
        }
        var endingStep = saved.isEmpty() ? 0 : saved.getLast().step() + 1;
        return ending(endingStep, expected, actual);
    }

    private static Optional<Divergence> compare(StepRecord saved, StepRecord again) {
        if (saved.seatIndex() != again.seatIndex() || !saved.window().equals(again.window())) {
            return Optional.of(new Divergence.Window(saved.step(), summary(saved), summary(again)));
        }
        if (!sameObservation(saved.observation(), again.observation())) {
            return Optional.of(new Divergence.Observation(saved.step(), observed(saved), observed(again)));
        }
        if (!saved.decision().equals(again.decision())) {
            return Optional.of(new Divergence.Decision(saved.step(), summary(saved), summary(again)));
        }
        return Optional.empty();
    }

    /**
     * Whether two observations are the same input to a policy. Table rules are compared by their effective value, so an
     * observation recorded before table rules existed matches a reproduction that attaches the served defaults, and one
     * recorded with the retired Tapestry boolean matches a reproduction that attaches the mode it meant.
     */
    private static boolean sameObservation(EntitledObservation saved, EntitledObservation again) {
        var current = again.withRules(again.tableRules().effective());
        if (saved.window() instanceof ActionRound original
                && original.specials().stream()
                        .map(PlayableSpecial::forecast)
                        .anyMatch(f -> f != null && f.singleTargetRecording())
                && current.window() instanceof ActionRound round) {
            var offers =
                    round.specials().stream().map(DivergenceFinder::asRecorded).toList();
            var window = new ActionRound(round.era(), round.round(), round.hand(), round.cards(), offers);
            current = new EntitledObservation(
                    current.seatIndex(),
                    current.faction(),
                    current.events(),
                    current.otherPlayerIds(),
                    window,
                    current.board(),
                    current.rules());
        }
        return saved.withRules(saved.tableRules().effective()).equals(current);
    }

    /** Compare only the choice visible in a single-target recording. Full recordings retain strict equality. */
    private static PlayableSpecial asRecorded(PlayableSpecial offer) {
        var forecast = offer.forecast();
        if (forecast == null || forecast.singleTargetRecording()) {
            return offer;
        }
        var target = forecast.reservations().stream()
                .max(Comparator.comparingInt(ReservationOption::printedWeight))
                .map(o -> new ReservationOption(o.catalogEventId(), o.outcomeIndex(), null))
                .stream()
                .toList();
        var recorded =
                new Forecast(forecast.preview(), !forecast.preview() && forecast.previewOnly(), false, target, true);
        return new PlayableSpecial(offer.action(), offer.shape(), offer.unavailableReason(), recorded);
    }

    private static Optional<Divergence> ending(int step, CaseResult expected, CaseResult actual) {
        if (expected.endReason() != actual.endReason()) {
            return Optional.of(new Divergence.EndReason(step, expected.endReason(), actual.endReason()));
        }
        if (!expected.winners().equals(actual.winners())) {
            return Optional.of(new Divergence.Winners(step, expected.winners(), actual.winners()));
        }
        if (!expected.finalScores().equals(actual.finalScores())) {
            return Optional.of(new Divergence.FinalScores(step, expected.finalScores(), actual.finalScores()));
        }
        if (expected.eras() != actual.eras()) {
            return Optional.of(new Divergence.Eras(step, expected.eras(), actual.eras()));
        }
        if (!expected.semanticDigest().equals(actual.semanticDigest())) {
            return Optional.of(new Divergence.SemanticDigest(step, expected.semanticDigest(), actual.semanticDigest()));
        }
        return Optional.empty();
    }

    private static Divergence.StepSummary summary(StepRecord step) {
        return new Divergence.StepSummary(step.seatIndex(), step.window(), step.decision());
    }

    private static Divergence.ObservedStep observed(StepRecord step) {
        return new Divergence.ObservedStep(step.seatIndex(), step.window(), step.observation());
    }
}
