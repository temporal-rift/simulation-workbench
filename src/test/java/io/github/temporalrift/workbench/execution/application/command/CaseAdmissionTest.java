package io.github.temporalrift.workbench.execution.application.command;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.List;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.execution.domain.run.AttemptFailedException;
import io.github.temporalrift.workbench.execution.domain.run.CaseRules;
import io.github.temporalrift.workbench.policy.application.port.in.PlayDecisionWindowUseCase.SeatPolicy;
import io.github.temporalrift.workbench.policy.domain.decision.BotPolicy;

class CaseAdmissionTest {
    @Test
    void rejectsUnsupportedPoliciesBeforeAnyDecision() {
        var policy = mock(BotPolicy.class);
        var seats = List.of(new SeatPolicy(0, "random", policy, 1));
        var rules = new CaseRules(new TreeMap<>(), "a".repeat(64));
        assertThatThrownBy(() -> CaseDriver.requirePlayable(rules, seats))
                .isInstanceOf(AttemptFailedException.class)
                .hasMessageContaining("two-slot");
    }

    @Test
    void rejectsRetiredPlacementBeforeConsultingAPolicy() {
        var policy = mock(BotPolicy.class);
        var seats = List.of(new SeatPolicy(0, "random", policy, 1));
        var properties = new TreeMap<String, Object>();
        properties.put("game.rules.standings.format", "ERA_PLACEMENT");
        var rules = new CaseRules(properties, "a".repeat(64));
        assertThatThrownBy(() -> CaseDriver.requirePlayable(rules, seats))
                .isInstanceOf(AttemptFailedException.class)
                .hasMessageContaining("Placement");
        verifyNoInteractions(policy);
    }
}
