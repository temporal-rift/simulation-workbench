package io.github.temporalrift.workbench.execution.application.command;

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.execution.domain.evidence.DecisionTranscript;
import io.github.temporalrift.workbench.execution.domain.port.out.CaseLane;
import io.github.temporalrift.workbench.execution.domain.port.out.EvidenceLedger;
import io.github.temporalrift.workbench.execution.domain.run.AttemptFailedException;
import io.github.temporalrift.workbench.execution.domain.run.CaseRules;
import io.github.temporalrift.workbench.execution.domain.run.LogicalCase;
import io.github.temporalrift.workbench.execution.domain.run.SeatPlan;
import io.github.temporalrift.workbench.policy.application.port.in.PlayDecisionWindowUseCase.SeatPolicy;
import io.github.temporalrift.workbench.policy.domain.baseline.BaselinePolicies;
import io.github.temporalrift.workbench.policy.domain.baseline.FactionSearchBundle;
import io.github.temporalrift.workbench.policy.domain.decision.BotPolicy;
import io.github.temporalrift.workbench.shared.game.Faction;

class CaseAdmissionTest {
    @Test
    void admitsCurrentBundlesBeforeOpeningTheLane() {
        var rules = new CaseRules(new TreeMap<>(), "a".repeat(64));
        for (var bundle : List.of(
                BaselinePolicies.RANDOM,
                BaselinePolicies.FACTION_GREEDY,
                BaselinePolicies.FACTION_SPREAD,
                FactionSearchBundle.defaults())) {
            var seats = List.of(new SeatPolicy(0, bundle.id(), bundle.policy(), 1));
            assertThatNoException().isThrownBy(() -> CaseDriver.requirePlayable(rules, seats));
        }
    }

    @Test
    void incompatibleReplayPreservesInterruptedEvidenceAndNeverOpensTheLane() {
        var evidence = mock(EvidenceLedger.class);
        var lane = mock(CaseLane.class);
        var driver = new CaseDriver(
                (_, rules, seats) -> CaseDriver.requirePlayable(rules, seats),
                null,
                null,
                null,
                evidence,
                Clock.systemUTC(),
                mock(ExecutionSettings.class));
        var game = mock(LogicalCase.class);
        when(game.seed()).thenReturn("1");
        when(game.seats()).thenReturn(List.of(new SeatPlan(0, Faction.WEAVERS, "random", "1")));
        var replay = new CaseDriver.Reproduction(UUID.randomUUID(), UUID.randomUUID(), DecisionTranscript.parse(""));
        var rules = new CaseRules(new TreeMap<>(), "a".repeat(64));

        assertThatThrownBy(() -> driver.replay(game, replay, null, rules, lane, null))
                .isInstanceOf(AttemptFailedException.class)
                .hasMessageContaining("two-slot");
        verifyNoInteractions(evidence, lane);
    }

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
