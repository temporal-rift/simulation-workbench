package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.Set;

import io.github.temporalrift.workbench.policy.domain.decision.BotPolicy;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyDecision;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;

/** Select once by the immutable seat faction, including on retries and non-action windows. */
record FactionSpecialist(BotPolicy utility, BotPolicy spread) implements BotPolicy {
    @Override
    public boolean supportsRoundPlans() {
        return true;
    }

    @Override
    public PolicyDecision decide(EntitledObservation view, Set<Candidate> excluded, PolicyEntropy entropy) {
        var policy = switch (view.faction()) {
            case PROPHETS, WEAVERS -> spread;
            case ACTIVISTS, ERASERS, REVISIONISTS -> utility;
        };
        return policy.decide(view, excluded, entropy);
    }
}
