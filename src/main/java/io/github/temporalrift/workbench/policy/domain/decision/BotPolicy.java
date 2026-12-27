package io.github.temporalrift.workbench.policy.domain.decision;

import java.util.Set;

import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;

/** A deterministic decision procedure over a frozen entitled observation. */
public interface BotPolicy {

    /** Only policies that can produce a complete two-slot plan can enter a new game. */
    default boolean supportsRoundPlans() {
        return false;
    }

    /**
     * Chooses among the canonically ordered candidates of the observation that are not excluded.
     * Returns {@link PolicyDecision.Exhausted} when none remains.
     */
    PolicyDecision decide(EntitledObservation observation, Set<Candidate> excluded, PolicyEntropy entropy);
}
