package io.github.temporalrift.workbench.execution.application.command;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import io.github.temporalrift.workbench.execution.application.port.in.RunBatchUseCase;
import io.github.temporalrift.workbench.execution.domain.port.out.AttemptTimings;
import io.github.temporalrift.workbench.execution.domain.port.out.CaseLane;
import io.github.temporalrift.workbench.execution.domain.port.out.CaseLedger;
import io.github.temporalrift.workbench.execution.domain.port.out.ExperimentSource;
import io.github.temporalrift.workbench.execution.domain.port.out.LaneProvider;
import io.github.temporalrift.workbench.execution.domain.port.out.RunRepository;
import io.github.temporalrift.workbench.execution.domain.reproduction.ManifestMismatchException;
import io.github.temporalrift.workbench.execution.domain.run.Attempt;
import io.github.temporalrift.workbench.execution.domain.run.AttemptFailedException;
import io.github.temporalrift.workbench.execution.domain.run.AttemptState;
import io.github.temporalrift.workbench.execution.domain.run.CaseCounts;
import io.github.temporalrift.workbench.execution.domain.run.CaseRules;
import io.github.temporalrift.workbench.execution.domain.run.Failure;
import io.github.temporalrift.workbench.execution.domain.run.LaneNotCleanException;
import io.github.temporalrift.workbench.execution.domain.run.LeaseLostException;
import io.github.temporalrift.workbench.execution.domain.run.Run;
import io.github.temporalrift.workbench.execution.domain.run.RunCancelledException;
import io.github.temporalrift.workbench.execution.domain.run.RunState;
import io.github.temporalrift.workbench.shared.execution.FailureCode;

/**
 * Executes the pending cases of running runs, each on a lane that fits its experiment, in an execution context of its
 * own. A claim opens a new attempt that owns the case through a renewable lease; every outcome is fenced by that
 * lease, so an interrupted or stalled worker can never overwrite a case another attempt recovered, and a logical case
 * is recorded as succeeded at most once. Every outcome hands the lane back, which closes the case's execution context
 * before another case gets it.
 */
public class RunBatchService implements RunBatchUseCase {

    /** What plays a claimed case: where it runs, how it is driven, and how its attempt is timed. */
    public record Playing(LaneProvider lanes, CaseDriver driver, AttemptTimings timings) {}

    private final RunRepository runs;
    private final CaseLedger cases;
    private final ExperimentSource experiments;
    private final Playing playing;
    private final Clock clock;
    private final ExecutionSettings settings;

    public RunBatchService(
            RunRepository runs,
            CaseLedger cases,
            ExperimentSource experiments,
            Playing playing,
            Clock clock,
            ExecutionSettings settings) {
        this.runs = runs;
        this.cases = cases;
        this.experiments = experiments;
        this.playing = playing;
        this.clock = clock;
        this.settings = settings;
    }

    @Override
    public void recoverAfterRestart() {
        cases.interruptAllRunning(clock.instant());
        playing.lanes().prepare();
    }

    @Override
    public void maintain() {
        cases.interruptExpired(clock.instant());
        runs.findByState(RunState.QUEUED).forEach(this::begin);
        settleRunning(runs.findByState(RunState.RUNNING));
        settleCancelling(runs.findByState(RunState.CANCELLING));
    }

    @Override
    public boolean runNextCase(String owner) {
        var freeFits = Set.copyOf(playing.lanes().freeLanes().values());
        var now = clock.instant();
        var claim = cases.claimNext(owner, now, now.plus(settings.lease()), freeFits);
        if (claim.isEmpty()) {
            return false;
        }
        var attempt = claim.get().attempt();
        var previous = claim.get().previous().orElse(null);
        var run = runs.find(claim.get().logicalCase().runId()).orElseThrow();
        var plan = experiments.plan(run.experimentId());
        if (plan.isEmpty()) {
            failRun(run, attempt, owner, now, "The frozen experiment is unavailable");
            return true;
        }
        var logicalCase = claim.get().logicalCase();
        Optional<CaseRules> rules;
        try {
            rules = experiments.rules(run.experimentId(), logicalCase.variantLabel());
        } catch (ManifestMismatchException e) {
            failRun(run, attempt, owner, now, e.getMessage());
            return true;
        }
        if (rules.isEmpty()) {
            failRun(
                    run,
                    attempt,
                    owner,
                    now,
                    "The frozen rules of variant " + logicalCase.variantLabel() + " are unavailable");
            return true;
        }
        var lane = playing.lanes().acquire(logicalCase.fit(), previous == null ? null : previous.laneId());
        if (lane.isEmpty()) {
            cases.release(attempt.attemptId(), owner);
            return false;
        }
        execute(claim.get(), plan.get(), rules.get(), lane.get(), owner);
        return true;
    }

    @Override
    public void shutdown(String owner) {
        cases.interruptOwnedBy(owner, clock.instant());
    }

    private void execute(
            CaseLedger.Claim claim, ExperimentSource.Plan plan, CaseRules rules, CaseLane lane, String owner) {
        try (lane) {
            playToOutcome(claim, plan, rules, lane, owner);
        }
    }

    /** Plays the attempt and records its outcome. */
    private void playToOutcome(
            CaseLedger.Claim claim, ExperimentSource.Plan plan, CaseRules rules, CaseLane lane, String owner) {
        var attempt = claim.attempt();
        var started = clock.instant();
        try {
            var result = playing.driver()
                    .play(claim.logicalCase(), attempt, plan, rules, lane, guard(attempt.attemptId(), claim, owner));
            ended(
                    claim,
                    lane,
                    started,
                    cases.succeed(attempt.attemptId(), owner, result, clock.instant()),
                    AttemptState.SUCCEEDED,
                    null);
        } catch (AttemptFailedException e) {
            ended(
                    claim,
                    lane,
                    started,
                    fail(attempt, owner, e.failure()),
                    AttemptState.FAILED,
                    e.failure().code());
        } catch (LaneNotCleanException _) {
            // The lane is reset when it is returned; the case was never played, so its claim goes back unspent.
            cases.release(attempt.attemptId(), owner);
        } catch (RunCancelledException _) {
            ended(
                    claim,
                    lane,
                    started,
                    cases.cancel(attempt.attemptId(), owner, clock.instant()),
                    AttemptState.CANCELLED,
                    null);
        } catch (LeaseLostException _) {
            // Another attempt owns the case now; nothing this worker holds is left to settle.
            ended(claim, lane, started, false, AttemptState.INTERRUPTED, null);
        } catch (RuntimeException e) {
            var failure = new Failure(FailureCode.EXECUTION_FAILED, describe(e));
            ended(claim, lane, started, fail(attempt, owner, failure), AttemptState.FAILED, failure.code());
        }
    }

    /** Reports the attempt's wall time; an attempt that no longer owns its case ended interrupted, whatever it saw. */
    private void ended(
            CaseLedger.Claim claim,
            CaseLane lane,
            Instant started,
            boolean owned,
            AttemptState state,
            FailureCode failure) {
        playing.timings()
                .ended(
                        lane.laneId(),
                        claim.logicalCase().seats().size(),
                        owned ? state : AttemptState.INTERRUPTED,
                        owned ? failure : null,
                        Duration.between(started, clock.instant()));
    }

    /** The frozen experiment is gone, so no case of the run can ever execute: the run itself fails. */
    private void failRun(Run run, Attempt attempt, String owner, Instant now, String message) {
        cases.release(attempt.attemptId(), owner);
        var reason = new Failure(FailureCode.CONTRACT_MISMATCH, message);
        if (runs.update(RunState.RUNNING, run.fail(now, reason))) {
            runs.cancelPendingCases(run.runId());
        }
    }

    private boolean fail(Attempt attempt, String owner, Failure failure) {
        var retry = failure.code().isRetryable() && attempt.ordinal() < settings.maxAttemptsPerCase();
        return cases.fail(attempt.attemptId(), owner, failure, retry, clock.instant()) != CaseLedger.FailOutcome.LOST;
    }

    private AttemptGuard guard(UUID attemptId, CaseLedger.Claim claim, String owner) {
        return new AttemptGuard() {
            private Instant lastBeat = clock.instant();

            @Override
            public void checkpoint() {
                var now = clock.instant();
                if (now.isBefore(lastBeat.plus(settings.heartbeat()))) {
                    return;
                }
                lastBeat = now;
                if (!cases.extendLease(attemptId, owner, now.plus(settings.lease()))) {
                    throw new LeaseLostException();
                }
                var state =
                        runs.find(claim.logicalCase().runId()).map(Run::state).orElse(RunState.CANCELLED);
                if (state == RunState.CANCELLING || state == RunState.CANCELLED) {
                    throw new RunCancelledException();
                }
            }
        };
    }

    private void begin(Run run) {
        runs.update(RunState.QUEUED, run.begin(clock.instant()));
    }

    private void settleRunning(List<Run> running) {
        var counts = countsOf(running);
        running.stream()
                .filter(run -> counts.get(run.runId()).unfinished() == 0)
                .forEach(run -> runs.update(RunState.RUNNING, run.complete(clock.instant())));
    }

    private void settleCancelling(List<Run> cancelling) {
        cancelling.forEach(run -> runs.cancelPendingCases(run.runId()));
        var counts = countsOf(cancelling);
        cancelling.stream()
                .filter(run -> counts.get(run.runId()).running() == 0)
                .forEach(run -> runs.update(RunState.CANCELLING, run.finishCancel(clock.instant())));
    }

    /** The case totals of all the given runs in one read; nothing is read when there are no runs. */
    private Map<UUID, CaseCounts> countsOf(List<Run> some) {
        return some.isEmpty()
                ? Map.of()
                : runs.countsOf(some.stream().map(Run::runId).toList());
    }

    private static String describe(RuntimeException e) {
        var message = e.getMessage();
        return message != null && !message.isBlank() ? message : e.getClass().getSimpleName();
    }
}
