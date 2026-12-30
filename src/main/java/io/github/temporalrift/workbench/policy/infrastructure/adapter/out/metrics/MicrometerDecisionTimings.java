package io.github.temporalrift.workbench.policy.infrastructure.adapter.out.metrics;

import java.util.function.Supplier;
import java.util.regex.Pattern;

import io.micrometer.core.instrument.MeterRegistry;

import io.github.temporalrift.workbench.policy.domain.decision.PolicyDecision;
import io.github.temporalrift.workbench.policy.domain.port.out.DecisionTimings;
import io.github.temporalrift.workbench.shared.game.Faction;

/** Only publish catalog identities, faction names and bounded protocol codes. */
public class MicrometerDecisionTimings implements DecisionTimings {
    private static final String POLICY = "policy";
    private static final String FACTION = "faction";
    private static final Pattern PROBLEM_CODE = Pattern.compile("4\\d{2}(-\\d{2})?");

    @Override
    public void rejected(String policyId, Faction faction, String code) {
        String label = code != null && PROBLEM_CODE.matcher(code).matches() ? code : "other";
        registry.counter("workbench.policy.rejections", POLICY, policyId, FACTION, faction.name(), "code", label)
                .increment();
    }

    @Override
    public void passed(String policyId, Faction faction, boolean forced) {
        registry.counter(
                        "workbench.policy.round.passes",
                        POLICY,
                        policyId,
                        FACTION,
                        faction.name(),
                        "reason",
                        forced ? "budget" : "chosen")
                .increment();
    }

    private final MeterRegistry registry;

    @Override
    public void opportunity(String policyId, Faction faction, Opportunity kind) {
        registry.counter(
                        "workbench.policy.opportunities",
                        POLICY,
                        policyId,
                        FACTION,
                        faction.name(),
                        "kind",
                        kind.name())
                .increment();
    }

    public MicrometerDecisionTimings(MeterRegistry registry) {
        this.registry = registry;
    }

    @Override
    public PolicyDecision time(String policyId, Supplier<PolicyDecision> decision) {
        return registry.timer("workbench.policy.decision", POLICY, policyId).record(decision);
    }
}
