package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.Set;

import io.github.temporalrift.workbench.policy.domain.decision.BotPolicy;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyDecision;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;

/** Select once by the immutable seat faction, including on retries and non-action windows. */
record FactionSpecialist(
        BotPolicy activists, BotPolicy erasers, BotPolicy prophets, BotPolicy revisionists, BotPolicy weavers)
        implements BotPolicy {
    @Override
    public boolean supportsRoundPlans() {
        return true;
    }

    @Override
    public PolicyDecision decide(EntitledObservation view, Set<Candidate> excluded, PolicyEntropy entropy) {
        var policy = switch (view.faction()) {
            case ACTIVISTS -> activists;
            case ERASERS -> erasers;
            case PROPHETS -> prophets;
            case REVISIONISTS -> revisionists;
            case WEAVERS -> weavers;
        };
        return policy.decide(view, excluded, entropy);
    }
}
