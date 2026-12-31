package io.github.temporalrift.workbench.execution.application.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.execution.domain.evidence.StepOutcome;
import io.github.temporalrift.workbench.execution.domain.evidence.StepRecord;
import io.github.temporalrift.workbench.execution.domain.reproduction.Divergence;
import io.github.temporalrift.workbench.execution.domain.run.CaseResult;
import io.github.temporalrift.workbench.execution.domain.run.FinalScore;
import io.github.temporalrift.workbench.execution.domain.run.WinType;
import io.github.temporalrift.workbench.execution.domain.run.Winner;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial.Forecast;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial.ReservationOption;
import io.github.temporalrift.workbench.policy.domain.observation.TableRules;
import io.github.temporalrift.workbench.policy.domain.observation.TapestryProtection;
import io.github.temporalrift.workbench.policy.domain.observation.TargetShape;
import io.github.temporalrift.workbench.shared.game.EndReason;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.game.SpecialAction;
import io.github.temporalrift.workbench.shared.window.WindowKind;
import io.github.temporalrift.workbench.shared.window.WindowRef;

class DivergenceFinderTest {

    private static final WindowRef WINDOW = WindowRef.of(WindowKind.HAND_SELECTION, 1);
    private static final String DIGEST = "d".repeat(64);

    @Test
    void comparesOnlyTheRecordedFirstMaximumButDetectsAChangedTargetOrFullPreview() {
        var event = new UUID(0, 7);
        var coordinate = new ReservationOption(event, 1, null);
        var saved = foresight(new Forecast(false, false, false, List.of(coordinate), true));
        var high = new ReservationOption(event, 1, 60);
        var low = new ReservationOption(event, 0, 40);
        var live = foresight(new Forecast(false, false, true, List.of(low, high)));
        var tie = foresight(new Forecast(false, false, true, List.of(new ReservationOption(event, 0, 60), high)));
        var changed = foresight(new Forecast(false, false, true, List.of(new ReservationOption(event, 0, 39), high)));
        assertThat(DivergenceFinder.first(saved, live, result(), result())).isEmpty();
        assertThat(DivergenceFinder.first(saved, saved, result(), result())).isEmpty();
        assertThat(DivergenceFinder.first(saved, tie, result(), result()))
                .get()
                .isInstanceOf(Divergence.Observation.class);
        assertThat(DivergenceFinder.first(live, changed, result(), result()))
                .get()
                .isInstanceOf(Divergence.Observation.class);
    }

    @Test
    void comparesRecordedPreviewModeWithoutInventingAdditionalModes() {
        var saved = foresight(new Forecast(true, false, false, List.of(), true));
        var live = foresight(new Forecast(true, true, true, List.of()));
        var changed = foresight(new Forecast(false, true, false, List.of()));
        assertThat(DivergenceFinder.first(saved, live, result(), result())).isEmpty();
        assertThat(DivergenceFinder.first(saved, changed, result(), result()))
                .get()
                .isInstanceOf(Divergence.Observation.class);
    }

    private static List<StepRecord> foresight(Forecast forecast) {
        var offer = new PlayableSpecial(SpecialAction.FORESIGHT, TargetShape.EVENT_OUTCOME, null, forecast);
        var window = new DecisionWindow.ActionRound(
                1, forecast.reservations().isEmpty() ? 1 : 2, List.of(), List.of(), List.of(offer));
        var view = new EntitledObservation(0, Faction.PROPHETS, List.of(), List.of(), window);
        return List.of(new StepRecord(
                0,
                0,
                window.ref(),
                Instant.EPOCH,
                view,
                new Candidate.RoundPlan(null, null),
                StepOutcome.ACCEPTED,
                null,
                null));
    }

    @Test
    void identicalAcceptedStepsAndEndingsDoNotDiverge() {
        var steps = List.of(step(0, 0, 1, "x"), step(1, 1, 2, "y"));

        assertThat(DivergenceFinder.first(steps, steps, result(), result())).isEmpty();
    }

    @Test
    void rejectionsAndLostAcknowledgementsAreTransportHistoryAndDoNotCount() {
        var saved = List.of(step(0, 0, 1, "rejected", StepOutcome.REJECTED), step(1, 0, 1, "x", StepOutcome.ACCEPTED));
        var again = List.of(step(0, 0, 1, "x", StepOutcome.ACCEPTED));

        assertThat(DivergenceFinder.first(saved, again, result(), result())).isEmpty();
    }

    @Test
    void aDifferentObservationIsTheFirstDivergenceAtThatStep() {
        var saved = List.of(step(0, 0, 1, "x"), step(1, 1, 2, "y"));
        var again = List.of(step(0, 0, 1, "x"), step(1, 1, 3, "y"));

        var divergence =
                DivergenceFinder.first(saved, again, result(), result()).orElseThrow();

        assertThat(divergence.step()).isEqualTo(1);
        assertThat(divergence).isInstanceOfSatisfying(Divergence.Observation.class, observation -> {
            assertThat(observation.expected().seatIndex()).isEqualTo(1);
            assertThat(observation.expected().observation().otherPlayerIds()).containsExactly(new UUID(0, 3));
            assertThat(observation.actual().observation().otherPlayerIds()).containsExactly(new UUID(0, 4));
        });
    }

    @Test
    void anObservationRecordedBeforeTableRulesMatchesAReproductionThatAttachesTheServedDefaults() {
        var saved = List.of(step(0, 0, 1, "x"));
        var attached = step(0, 0, 1, "x");
        var again = List.of(new StepRecord(
                attached.step(),
                attached.seatIndex(),
                attached.window(),
                attached.logicalTime(),
                attached.observation().withRules(TableRules.DEFAULTS),
                attached.decision(),
                attached.outcome(),
                null,
                null));

        assertThat(DivergenceFinder.first(saved, again, result(), result())).isEmpty();
    }

    @Test
    void anObservationRecordedWithTheRetiredTapestryBooleanMatchesTheModeItMeant() {
        var attached = step(0, 0, 1, "x");
        var recorded = new TableRules(true, 0, -1, -2, false, null, null, null, null, null);
        var saved = List.of(withRules(attached, recorded));
        var again = List.of(withRules(attached, TableRules.DEFAULTS));

        assertThat(DivergenceFinder.first(saved, again, result(), result())).isEmpty();
    }

    @Test
    void anObservationRecordedWithTheBooleanOnDivergesFromTheDefaultMode() {
        var attached = step(0, 0, 1, "x");
        var recorded = new TableRules(true, 0, -1, -2, true, null, null, null, null, null);

        assertThat(DivergenceFinder.first(
                                List.of(withRules(attached, recorded)),
                                List.of(withRules(attached, TableRules.DEFAULTS)),
                                result(),
                                result())
                        .orElseThrow())
                .isInstanceOf(Divergence.Observation.class);
    }

    private static StepRecord withRules(StepRecord step, TableRules rules) {
        return new StepRecord(
                step.step(),
                step.seatIndex(),
                step.window(),
                step.logicalTime(),
                step.observation().withRules(rules),
                step.decision(),
                step.outcome(),
                null,
                null);
    }

    @Test
    void aReproductionUnderOtherTableRulesIsAnObservationDivergence() {
        var saved = List.of(step(0, 0, 1, "x"));
        var attached = step(0, 0, 1, "x");
        var other = new TableRules(false, 0, -1, -2, TapestryProtection.CONFLICT_STANDS);
        var again = List.of(new StepRecord(
                attached.step(),
                attached.seatIndex(),
                attached.window(),
                attached.logicalTime(),
                attached.observation().withRules(other),
                attached.decision(),
                attached.outcome(),
                null,
                null));

        assertThat(DivergenceFinder.first(saved, again, result(), result()).orElseThrow())
                .isInstanceOf(Divergence.Observation.class);
    }

    @Test
    void aDifferentAcceptedDecisionIsADecisionDivergence() {
        var saved = List.of(step(0, 0, 1, "x"));
        var again = List.of(step(0, 0, 1, "z"));

        var divergence =
                DivergenceFinder.first(saved, again, result(), result()).orElseThrow();

        assertThat(divergence).isInstanceOfSatisfying(Divergence.Decision.class, decision -> {
            assertThat(decision.expected().decision()).isEqualTo(keep("x"));
            assertThat(decision.actual().decision()).isEqualTo(keep("z"));
        });
    }

    @Test
    void aDifferentSeatOrWindowIsAWindowDivergence() {
        var saved = List.of(step(0, 0, 1, "x"));
        var again = List.of(step(0, 1, 1, "x"));

        assertThat(DivergenceFinder.first(saved, again, result(), result()).orElseThrow())
                .isInstanceOf(Divergence.Window.class);
    }

    @Test
    void aReproductionThatStopsEarlyMissesTheStepTheCaseHad() {
        var saved = List.of(step(0, 0, 1, "x"), step(1, 1, 1, "y"));
        var again = List.of(step(0, 0, 1, "x"));

        var divergence =
                DivergenceFinder.first(saved, again, result(), result()).orElseThrow();

        assertThat(divergence.step()).isEqualTo(1);
        assertThat(divergence).isInstanceOf(Divergence.MissingStep.class);
    }

    @Test
    void aReproductionThatGoesOnAddsAStepTheCaseDidNotHave() {
        var saved = List.of(step(0, 0, 1, "x"));
        var again = List.of(step(0, 0, 1, "x"), step(1, 1, 1, "y"));

        var divergence =
                DivergenceFinder.first(saved, again, result(), result()).orElseThrow();

        assertThat(divergence.step()).isEqualTo(1);
        assertThat(divergence).isInstanceOf(Divergence.UnexpectedStep.class);
    }

    @Test
    void whenEveryStepAgreesTheEndingIsCompared() {
        var steps = List.of(step(0, 0, 1, "x"), step(1, 1, 1, "y"));

        var reason = DivergenceFinder.first(
                steps, steps, result(), result(EndReason.TIMELINE_COLLAPSED, winner(0), 30, DIGEST));
        var winners = DivergenceFinder.first(
                steps, steps, result(), result(EndReason.WIN_CONDITION_MET, winner(1), 30, DIGEST));
        var scores = DivergenceFinder.first(
                steps, steps, result(), result(EndReason.WIN_CONDITION_MET, winner(0), 31, DIGEST));
        var digest = DivergenceFinder.first(
                steps, steps, result(), result(EndReason.WIN_CONDITION_MET, winner(0), 30, "e".repeat(64)));

        assertThat(reason.orElseThrow()).isInstanceOf(Divergence.EndReason.class);
        assertThat(winners.orElseThrow()).isInstanceOf(Divergence.Winners.class);
        assertThat(scores.orElseThrow()).isInstanceOf(Divergence.FinalScores.class);
        assertThat(digest.orElseThrow()).isInstanceOf(Divergence.SemanticDigest.class);
        assertThat(reason.orElseThrow().step()).isEqualTo(2);
    }

    private static StepRecord step(int step, int seat, int other, String decision) {
        return step(step, seat, other, decision, StepOutcome.ACCEPTED);
    }

    /** {@code other} makes the observation differ: it is the one other participant the seat sees. */
    private static StepRecord step(int step, int seat, int other, String decision, StepOutcome outcome) {
        var observation = new EntitledObservation(
                seat,
                Faction.ERASERS,
                List.of(),
                List.of(new UUID(0, other + 1)),
                new DecisionWindow.HandSelection(1, List.of(), 1));
        return new StepRecord(
                step,
                seat,
                WINDOW,
                Instant.parse("2026-01-01T00:00:00Z"),
                observation,
                keep(decision),
                outcome,
                null,
                null);
    }

    private static Candidate keep(String card) {
        return new Candidate.KeepHand(List.of(UUID.nameUUIDFromBytes(card.getBytes(StandardCharsets.UTF_8))));
    }

    private static Winner winner(int seat) {
        return new Winner(seat, Faction.ERASERS, WinType.SCORE_THRESHOLD);
    }

    private static CaseResult result() {
        return result(EndReason.WIN_CONDITION_MET, winner(0), 30, DIGEST);
    }

    private static CaseResult result(EndReason reason, Winner winner, int score, String digest) {
        return new CaseResult(
                reason, List.of(winner), List.of(new FinalScore(0, Faction.ERASERS, score)), 3, 2, 2, digest);
    }
}
