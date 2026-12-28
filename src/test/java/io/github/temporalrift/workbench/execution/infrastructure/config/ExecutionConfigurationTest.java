package io.github.temporalrift.workbench.execution.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.execution.application.command.CaseDriver;
import io.github.temporalrift.workbench.execution.application.command.ExecutionSettings;
import io.github.temporalrift.workbench.execution.domain.port.out.CaseLane;
import io.github.temporalrift.workbench.execution.domain.port.out.DecisionRuntime;
import io.github.temporalrift.workbench.execution.domain.port.out.EvidenceLedger;
import io.github.temporalrift.workbench.execution.domain.port.out.ExperimentSource;
import io.github.temporalrift.workbench.execution.domain.run.Attempt;
import io.github.temporalrift.workbench.execution.domain.run.AttemptFailedException;
import io.github.temporalrift.workbench.execution.domain.run.CaseRules;
import io.github.temporalrift.workbench.execution.domain.run.LogicalCase;
import io.github.temporalrift.workbench.execution.domain.run.SeatPlan;
import io.github.temporalrift.workbench.policy.domain.decision.BotPolicy;
import io.github.temporalrift.workbench.shared.game.Faction;

class ExecutionConfigurationTest {
    private final EvidenceLedger evidence = mock(EvidenceLedger.class);
    private final CaseLane lane = mock(CaseLane.class);
    private final LogicalCase game = mock(LogicalCase.class);
    private final BotPolicy policy = mock(BotPolicy.class);
    private final CaseRules rules = new CaseRules(new TreeMap<>(), "a".repeat(64));
    private CaseDriver driver;

    @BeforeEach
    void setUp() {
        var configuration = new ExecutionConfiguration();
        var decisions = mock(DecisionRuntime.class);
        driver = configuration.caseDriver(
                configuration.gameAdmission(),
                decisions,
                null,
                null,
                evidence,
                Clock.systemUTC(),
                mock(ExecutionSettings.class));
        var seat = new SeatPlan(0, Faction.WEAVERS, "random", "1");
        when(game.seed()).thenReturn("1");
        when(game.seats()).thenReturn(List.of(seat));
        when(decisions.policy(seat.policyId(), seat.policyVersion(), seat.policyParameters()))
                .thenReturn(Optional.of(policy));
    }

    @Test
    void productionAdmissionRejectsUnsupportedPolicyBeforeOpeningOrPinningEvidence() {
        assertThatThrownBy(() -> driver.play(game, null, null, rules, lane, null))
                .isInstanceOf(AttemptFailedException.class)
                .hasMessageContaining("two-slot");
        verifyNoInteractions(evidence, lane);
    }

    @Test
    void planCapablePolicyReachesTheLaneAndPreservesItsOpeningFailure() {
        when(policy.supportsRoundPlans()).thenReturn(true);
        var failure = new IllegalStateException("Lane unavailable");
        when(lane.open(any())).thenThrow(failure);
        var plan = new ExperimentSource.Plan("b".repeat(64), "{}", 1, 30, 2, List.of());
        var attempt = mock(Attempt.class);

        assertThatThrownBy(() -> driver.play(game, attempt, plan, rules, lane, null))
                .isSameAs(failure);
    }
}
