package io.github.temporalrift.workbench.policy.domain.port.out;

import java.util.function.Supplier;

import io.github.temporalrift.workbench.policy.domain.decision.PolicyDecision;
import io.github.temporalrift.workbench.shared.game.Faction;

/** Observes decision duration and submission outcomes without receiving private plans. */
@FunctionalInterface
public interface DecisionTimings {

    /** Produces the decision and records its duration under the policy's id. */
    PolicyDecision time(String policyId, Supplier<PolicyDecision> decision);

    default void rejected(String policyId, Faction faction, String code) {}

    default void passed(String policyId, Faction faction, boolean forced) {}

    enum Opportunity {
        PASS_WITH_CARD,
        PASS_NO_CARD,
        NO_PENDING,
        MOVE_UNAVAILABLE,
        NO_ALTERNATIVE,
        MOVE_PREFERRED,
        KEEP_PREFERRED
    }

    default void opportunity(String policyId, Faction faction, Opportunity kind) {}

    static DecisionTimings untimed() {
        return (_, decision) -> decision.get();
    }
}
