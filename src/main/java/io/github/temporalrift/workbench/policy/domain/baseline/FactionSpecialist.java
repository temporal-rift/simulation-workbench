package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import io.github.temporalrift.workbench.policy.domain.decision.BotPolicy;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyDecision;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.shared.game.Faction;

/** Select once by the immutable seat faction, including on retries and non-action windows. */
record FactionSpecialist(Map<Faction, BotPolicy> policies) implements BotPolicy {
    FactionSpecialist {
        policies = Map.copyOf(policies);
        if (!policies.keySet().equals(EnumSet.allOf(Faction.class))) {
            throw new IllegalArgumentException("Every faction requires a policy");
        }
    }

    @Override
    public boolean supportsRoundPlans() {
        return true;
    }

    @Override
    public PolicyDecision decide(EntitledObservation view, Set<Candidate> excluded, PolicyEntropy entropy) {
        return policies.get(view.faction()).decide(view, excluded, entropy);
    }
}
