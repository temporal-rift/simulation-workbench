package io.github.temporalrift.workbench.policy.infrastructure.adapter.out.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.policy.domain.port.out.DecisionTimings.Opportunity;
import io.github.temporalrift.workbench.shared.game.Faction;

class MicrometerDecisionTimingsTest {
    @Test
    void groupsUnrecognizedReasonsAndSeparatesAcceptedPasses() {
        var registry = new SimpleMeterRegistry();
        try {
            var metrics = new MicrometerDecisionTimings(registry);
            var faction = Faction.PROPHETS;
            String policy = "faction-utility";
            metrics.rejected(policy, faction, "422-03");
            metrics.rejected(policy, faction, "private-detail");
            metrics.rejected(policy, faction, "unexpected");
            metrics.passed(policy, faction, true);
            metrics.passed(policy, faction, false);
            var failures = "workbench.policy.rejections";
            var passes = "workbench.policy.round.passes";
            assertThat(registry.get(failures).tag("code", "422-03").counter().count())
                    .isEqualTo(1);
            assertThat(registry.get(failures).tag("code", "other").counter().count())
                    .isEqualTo(2);
            assertThat(registry.get(passes).tag("reason", "budget").counter().count())
                    .isEqualTo(1);
            assertThat(registry.get(passes).tag("reason", "chosen").counter().count())
                    .isEqualTo(1);
            metrics.opportunity(policy, faction, Opportunity.PASS_WITH_CARD);
            assertThat(registry.get("workbench.policy.opportunities")
                            .tag("kind", "PASS_WITH_CARD")
                            .counter()
                            .count())
                    .isEqualTo(1);
            assertThat(registry.getMeters()).hasSize(5);
        } finally {
            registry.close();
        }
    }
}
