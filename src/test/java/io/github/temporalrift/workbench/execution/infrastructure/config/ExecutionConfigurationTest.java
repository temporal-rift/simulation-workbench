package io.github.temporalrift.workbench.execution.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.execution.application.command.ExecutionSettings;
import io.github.temporalrift.workbench.execution.domain.port.out.CaseLane;
import io.github.temporalrift.workbench.execution.domain.port.out.DecisionRuntime;
import io.github.temporalrift.workbench.execution.domain.port.out.EvidenceLedger;
import io.github.temporalrift.workbench.execution.domain.run.AttemptFailedException;
import io.github.temporalrift.workbench.execution.domain.run.CaseRules;
import io.github.temporalrift.workbench.execution.domain.run.LogicalCase;
import io.github.temporalrift.workbench.execution.domain.run.SeatPlan;
import io.github.temporalrift.workbench.policy.domain.decision.BotPolicy;
import io.github.temporalrift.workbench.shared.game.Faction;

class ExecutionConfigurationTest {
    @Test
    void productionAdmissionRejectsUnsupportedPolicyBeforeOpeningOrPinningEvidence() {
        var configuration = new ExecutionConfiguration();
        var decisions = mock(DecisionRuntime.class);
        var evidence = mock(EvidenceLedger.class);
        var lane = mock(CaseLane.class);
        var driver = configuration.caseDriver(
                configuration.gameAdmission(),
                decisions,
                null,
                null,
                evidence,
                Clock.systemUTC(),
                mock(ExecutionSettings.class));
        var game = mock(LogicalCase.class);
        var seat = new SeatPlan(0, Faction.WEAVERS, "random", "1");
        when(game.seed()).thenReturn("1");
        when(game.seats()).thenReturn(List.of(seat));
        when(decisions.policy(seat.policyId(), seat.policyVersion(), seat.policyParameters()))
                .thenReturn(Optional.of(mock(BotPolicy.class)));
        var rules = new CaseRules(new TreeMap<>(), "a".repeat(64));

        assertThatThrownBy(() -> driver.play(game, null, null, rules, lane, null))
                .isInstanceOf(AttemptFailedException.class)
                .hasMessageContaining("two-slot");
        verifyNoInteractions(evidence, lane);
    }
}
