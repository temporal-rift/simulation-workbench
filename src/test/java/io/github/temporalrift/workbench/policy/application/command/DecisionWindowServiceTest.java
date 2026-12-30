package io.github.temporalrift.workbench.policy.application.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.policy.PolicyFixtures;
import io.github.temporalrift.workbench.policy.application.port.in.PlayDecisionWindowUseCase.DecisionResult;
import io.github.temporalrift.workbench.policy.application.port.in.PlayDecisionWindowUseCase.SeatPolicy;
import io.github.temporalrift.workbench.policy.domain.baseline.BaselinePolicies;
import io.github.temporalrift.workbench.policy.domain.decision.BotPolicy;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyDecision;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.decision.Reconciliation;
import io.github.temporalrift.workbench.policy.domain.decision.SubmissionOutcome;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.port.out.DecisionTimings;
import io.github.temporalrift.workbench.policy.domain.port.out.ParticipantGateway;
import io.github.temporalrift.workbench.shared.game.Faction;

class DecisionWindowServiceTest {
    @Test
    void countsRejectedAttemptsSeparatelyFromAcceptedPasses() {
        var gateway = new FakeGateway();
        gateway.observations.put(0, PolicyFixtures.actionRound(Faction.ERASERS));
        gateway.rejectFirst = 2;
        var outcomes = new ArrayList<String>();
        var timings = new DecisionTimings() {
            @Override
            public PolicyDecision time(String policyId, Supplier<PolicyDecision> decision) {
                return decision.get();
            }

            @Override
            public void rejected(String policyId, Faction faction, String code) {
                outcomes.add(code);
            }

            @Override
            public void passed(String policyId, Faction faction, boolean forced) {
                outcomes.add(forced ? "forced" : "chosen");
            }

            @Override
            public void opportunity(String policyId, Faction faction, Opportunity kind) {
                outcomes.add(kind.name());
            }
        };
        var service = new DecisionWindowService(gateway, timings);
        service.play(List.of(new SeatPolicy(0, "test", BaselinePolicies.FACTION_GREEDY.policy(), 5)), 2);
        BotPolicy pass = (view, excluded, entropy) -> new PolicyDecision.Chosen(new Candidate.RoundPlan(null, null));
        service.play(List.of(new SeatPolicy(0, "test", pass, 5)), 2);
        assertThat(outcomes)
                .containsExactly("422-03", "422-03", "forced", "PASS_WITH_CARD", "chosen", "PASS_WITH_CARD");
    }

    private static final int BUDGET = 3;

    @Test
    void refusalOfAnExactReplayCannotBeReplacedByAnEmptyPlan() {
        var gateway = new FakeGateway();
        gateway.observations.put(0, PolicyFixtures.actionRound(Faction.ERASERS));
        gateway.rejectFirst = 1;
        var policy = new BotPolicy() {
            @Override
            public boolean supportsRoundPlans() {
                return true;
            }

            @Override
            public boolean allowsFallback() {
                return false;
            }

            @Override
            public PolicyDecision decide(
                    EntitledObservation observation, Set<Candidate> excluded, PolicyEntropy entropy) {
                return excluded.isEmpty()
                        ? BaselinePolicies.FACTION_GREEDY.policy().decide(observation, excluded, entropy)
                        : new PolicyDecision.Exhausted();
            }
        };
        assertThat(play(gateway, policy, 1)).isInstanceOf(DecisionResult.PolicyExhausted.class);
        assertThat(gateway.submissions).isEmpty();
    }

    @Test
    void everySeatIsObservedAndDecidedBeforeAnySubmission() {
        var gateway = new FakeGateway();
        gateway.observations.put(0, PolicyFixtures.actionRound(Faction.ERASERS));
        gateway.observations.put(1, withSeat(PolicyFixtures.actionRound(Faction.PROPHETS), 1));
        var decided = new ArrayList<String>();
        BotPolicy recording = (observation, excluded, entropy) -> {
            decided.add("decide" + observation.seatIndex() + ":submissionsSoFar=" + gateway.submissions.size());
            return BaselinePolicies.RANDOM.policy().decide(observation, excluded, entropy);
        };

        new DecisionWindowService(gateway, DecisionTimings.untimed())
                .play(
                        List.of(new SeatPolicy(1, "test", recording, 5), new SeatPolicy(0, "test", recording, 5)),
                        BUDGET);

        assertThat(decided).containsExactly("decide0:submissionsSoFar=0", "decide1:submissionsSoFar=0");
        assertThat(gateway.log).startsWith("observe0", "observe1");
        assertThat(gateway.submissions.keySet()).containsExactlyInAnyOrder(0, 1);
    }

    @Test
    void rejectedCandidateIsExcludedAndReselectedFromRefreshedObservation() {
        var gateway = new FakeGateway();
        gateway.observations.put(0, PolicyFixtures.actionRound(Faction.ERASERS));
        gateway.rejectFirst = 1;

        var result = play(gateway, BaselinePolicies.FACTION_GREEDY.policy());

        var submitted = (DecisionResult.Submitted) result;
        assertThat(submitted.rejectionCodes()).containsExactly("422-03");
        assertThat(gateway.submitted).hasSize(2);
        assertThat(gateway.submitted.get(1)).isNotEqualTo(gateway.submitted.get(0));
        assertThat(gateway.log.stream().filter("observe0"::equals)).hasSize(2);
    }

    @Test
    void budgetExhaustionFallsBackToAnAvailablePass() {
        var gateway = new FakeGateway();
        gateway.observations.put(0, PolicyFixtures.actionRound(Faction.ERASERS));
        gateway.rejectAllExceptFallbacks = true;

        var result = play(gateway, BaselinePolicies.FACTION_GREEDY.policy());

        var submitted = (DecisionResult.Submitted) result;
        assertThat(submitted.candidate()).isEqualTo(new Candidate.RoundPlan(null, null));
        assertThat(submitted.rejectionCodes()).hasSize(BUDGET);
    }

    @Test
    void rejectionBudgetOfOneSkipsPolicyReselectionAndSubmitsFallback() {
        var gateway = new FakeGateway();
        gateway.observations.put(0, PolicyFixtures.actionRound(Faction.ERASERS));
        gateway.rejectFirst = 1;
        var first = new Candidate.PlayCard(PolicyFixtures.id(0x2001), new Target.Player(PolicyFixtures.id(0x01)));
        var decideCalls = new ArrayList<Set<Candidate>>();
        BotPolicy stub = (observation, excluded, entropy) -> {
            decideCalls.add(new HashSet<>(excluded));
            return new PolicyDecision.Chosen(first);
        };

        var result = play(gateway, stub, 1);

        var submitted = (DecisionResult.Submitted) result;
        assertThat(submitted.candidate()).isEqualTo(new Candidate.Pass());
        assertThat(submitted.rejectionCodes()).hasSize(1);
        assertThat(decideCalls).hasSize(1);
        assertThat(gateway.submitted).containsExactly(first, new Candidate.Pass());
    }

    @Test
    void rejectionBudgetOfTwoReselectsOnceThenSubmitsFallback() {
        var gateway = new FakeGateway();
        gateway.observations.put(0, PolicyFixtures.actionRound(Faction.ERASERS));
        gateway.rejectFirst = 2;
        var first = new Candidate.PlayCard(PolicyFixtures.id(0x2001), new Target.Player(PolicyFixtures.id(0x01)));
        var second = new Candidate.PlayCard(PolicyFixtures.id(0x2002), new Target.Player(PolicyFixtures.id(0x01)));
        var decideCalls = new ArrayList<Set<Candidate>>();
        BotPolicy stub = (observation, excluded, entropy) -> {
            decideCalls.add(new HashSet<>(excluded));
            return new PolicyDecision.Chosen(decideCalls.size() == 1 ? first : second);
        };

        var result = play(gateway, stub, 2);

        var submitted = (DecisionResult.Submitted) result;
        assertThat(submitted.candidate()).isEqualTo(new Candidate.Pass());
        assertThat(submitted.rejectionCodes()).hasSize(2);
        assertThat(decideCalls).hasSize(2);
        assertThat(decideCalls.get(1)).containsExactly(first);
        assertThat(gateway.submitted).containsExactly(first, second, new Candidate.Pass());
    }

    @Test
    void spentBudgetWithoutFallbackReturnsPolicyExhausted() {
        var gateway = new FakeGateway();
        gateway.observations.put(0, PolicyFixtures.terminal(Faction.ERASERS));
        gateway.rejectFirst = 1;
        var decideCalls = new ArrayList<Set<Candidate>>();
        BotPolicy stub = (observation, excluded, entropy) -> {
            decideCalls.add(new HashSet<>(excluded));
            return new PolicyDecision.Chosen(new Candidate.ConfirmReady());
        };

        var result = play(gateway, stub, 1);

        assertThat(result).isInstanceOf(DecisionResult.PolicyExhausted.class);
        assertThat(((DecisionResult.PolicyExhausted) result).rejectionCodes()).hasSize(1);
        assertThat(decideCalls).hasSize(1);
        assertThat(gateway.submitted).hasSize(1);
    }

    @Test
    void exhaustionWithoutPassReturnsPolicyExhausted() {
        var gateway = new FakeGateway();
        gateway.observations.put(0, PolicyFixtures.terminal(Faction.ERASERS));
        gateway.rejectFirst = 5;

        var result = play(gateway, BaselinePolicies.RANDOM.policy());

        assertThat(result).isInstanceOf(DecisionResult.PolicyExhausted.class);
        assertThat(((DecisionResult.PolicyExhausted) result).rejectionCodes()).hasSize(1);
    }

    @Test
    void rejectedOnlyOptionExhaustsWithoutRetry() {
        var gateway = new FakeGateway();
        gateway.observations.put(0, PolicyFixtures.paradox(Faction.PROPHETS, true));
        gateway.rejectFirst = 5;

        var result = play(gateway, BaselinePolicies.RANDOM.policy());

        assertThat(result).isInstanceOf(DecisionResult.PolicyExhausted.class);
    }

    @Test
    void lostResponseForAnAcceptedSubmissionIsRecoveredWithoutResubmitting() {
        var gateway = new FakeGateway();
        gateway.observations.put(0, PolicyFixtures.actionRound(Faction.ERASERS));
        gateway.loseResponse = true;

        var result = play(gateway, BaselinePolicies.RANDOM.policy());

        var submitted = (DecisionResult.Submitted) result;
        assertThat(submitted.recovered()).isTrue();
        assertThat(gateway.submitted).hasSize(1);
        assertThat(gateway.acceptedCount).isEqualTo(1);
        assertThat(submitted.candidate()).isEqualTo(gateway.submitted.getFirst());
    }

    @Test
    void lostResponseForAnUnacceptedSubmissionIsResubmittedOnce() {
        var gateway = new FakeGateway();
        gateway.observations.put(0, PolicyFixtures.actionRound(Faction.ERASERS));
        gateway.loseResponse = true;
        gateway.lostSubmissionIsNotAccepted = true;

        var result = play(gateway, BaselinePolicies.RANDOM.policy());

        assertThat(((DecisionResult.Submitted) result).recovered()).isFalse();
        assertThat(gateway.submitted).hasSize(2).containsOnly(gateway.submitted.getFirst());
        assertThat(gateway.acceptedCount).isEqualTo(1);
    }

    @Test
    void pendingAcceptedStateNeverTriggersAResubmission() {
        var gateway = new FakeGateway();
        gateway.observations.put(0, PolicyFixtures.actionRound(Faction.ERASERS));
        gateway.loseResponse = true;
        gateway.pendingReconciliation = true;

        var result = play(gateway, BaselinePolicies.RANDOM.policy());

        assertThat(result).isInstanceOf(DecisionResult.ReconciliationPending.class);
        assertThat(gateway.submitted).hasSize(1);
    }

    @Test
    void pendingSeatKeepsTheOutcomesOfTheOtherSeats() {
        var gateway = new FakeGateway();
        gateway.observations.put(0, PolicyFixtures.actionRound(Faction.ERASERS));
        gateway.observations.put(1, withSeat(PolicyFixtures.actionRound(Faction.PROPHETS), 1));
        gateway.loseResponse = true;
        gateway.lostSeat = 1;
        gateway.pendingReconciliation = true;
        var policy = BaselinePolicies.RANDOM.policy();

        var results = new DecisionWindowService(gateway, DecisionTimings.untimed())
                .play(List.of(new SeatPolicy(0, "test", policy, 1), new SeatPolicy(1, "test", policy, 1)), BUDGET);

        assertThat(results.get(0).result()).isInstanceOf(DecisionResult.Submitted.class);
        assertThat(results.get(1).result()).isInstanceOf(DecisionResult.ReconciliationPending.class);
        assertThat(gateway.submitted).hasSize(2);
    }

    @Test
    void definiteNonAcceptanceAfterTheRetryIsNotReportedAsPending() {
        var gateway = new FakeGateway();
        gateway.observations.put(0, PolicyFixtures.actionRound(Faction.ERASERS));
        gateway.loseEveryResponse = true;

        var result = play(gateway, BaselinePolicies.RANDOM.policy());

        assertThat(result).isInstanceOf(DecisionResult.NotAccepted.class);
        assertThat(gateway.submitted).hasSize(2);
        assertThat(gateway.acceptedCount).isZero();
    }

    private static DecisionResult play(FakeGateway gateway, BotPolicy policy) {
        return play(gateway, policy, BUDGET);
    }

    private static DecisionResult play(FakeGateway gateway, BotPolicy policy, int budget) {
        return new DecisionWindowService(gateway, DecisionTimings.untimed())
                .play(List.of(new SeatPolicy(0, "test", policy, 99)), budget)
                .getFirst()
                .result();
    }

    private static EntitledObservation withSeat(EntitledObservation observation, int seat) {
        return new EntitledObservation(
                seat, observation.faction(), observation.events(), observation.otherPlayerIds(), observation.window());
    }

    /** In-memory participant gateway with scriptable rejections and lost responses. */
    private static final class FakeGateway implements ParticipantGateway {
        final Map<Integer, EntitledObservation> observations = new HashMap<>();
        final Map<Integer, Candidate> submissions = new HashMap<>();
        final List<Candidate> submitted = new ArrayList<>();
        final List<String> log = new ArrayList<>();
        int rejectFirst;
        boolean rejectAllExceptFallbacks;
        boolean loseResponse;
        boolean loseEveryResponse;
        int lostSeat;
        boolean lostSubmissionIsNotAccepted;
        boolean pendingReconciliation;
        int acceptedCount;
        private boolean lostOnce;

        @Override
        public EntitledObservation observe(int seatIndex) {
            log.add("observe" + seatIndex);
            return observations.get(seatIndex);
        }

        @Override
        public SubmissionOutcome submit(int seatIndex, Candidate candidate) {
            log.add("submit" + seatIndex);
            submitted.add(candidate);
            if (rejectFirst > 0) {
                rejectFirst--;
                return new SubmissionOutcome.Rejected("422-03");
            }
            if (rejectAllExceptFallbacks && !candidate.isFallback()) {
                return new SubmissionOutcome.Rejected("422-03");
            }
            if (loseEveryResponse) {
                return new SubmissionOutcome.Unacknowledged();
            }
            if (loseResponse && seatIndex == lostSeat && !lostOnce) {
                lostOnce = true;
                if (!lostSubmissionIsNotAccepted) {
                    accept(seatIndex, candidate);
                }
                return new SubmissionOutcome.Unacknowledged();
            }
            accept(seatIndex, candidate);
            return new SubmissionOutcome.Accepted();
        }

        private void accept(int seatIndex, Candidate candidate) {
            acceptedCount++;
            submissions.put(seatIndex, candidate);
        }

        @Override
        public Reconciliation reconcile(int seatIndex) {
            if (pendingReconciliation) {
                return new Reconciliation.Pending();
            }
            var accepted = submissions.get(seatIndex);
            return accepted == null ? new Reconciliation.NotAccepted() : new Reconciliation.Accepted(accepted);
        }
    }
}
