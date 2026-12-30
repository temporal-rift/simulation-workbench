package io.github.temporalrift.workbench.policy.domain.baseline;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.policy.domain.decision.BotPolicy;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyDecision;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;

class FactionSelectorTest {
    @Test
    void selectorUsesOnlyItsAssignedDelegateAcrossWindowsAndRetries() {
        var before = PinnedDecisions.corpus();
        var observations = PinnedDecisions.corpus();
        for (var view : observations) {
            var reference = switch (view.faction()) {
                case ACTIVISTS, WEAVERS -> BaselinePolicies.FACTION_UTILITY;
                case ERASERS, PROPHETS -> BaselinePolicies.ANTICIPATION;
                case REVISIONISTS -> BaselinePolicies.MONTE_CARLO;
            };
            verifyDelegate(view, reference.policy());
        }
        assertThat(observations).isEqualTo(before);
    }

    private static void verifyDelegate(EntitledObservation view, BotPolicy delegate) {
        Set<Candidate> excluded = Set.of();
        for (int retry = 0; retry < 2; retry++) {
            var expected =
                    PolicyEntropy.derive(47, view.seatIndex(), view.window().ref(), retry);
            var actual =
                    PolicyEntropy.derive(47, view.seatIndex(), view.window().ref(), retry);
            var decision = BaselinePolicies.SELECTOR.policy().decide(view, excluded, actual);
            assertThat(decision).isEqualTo(delegate.decide(view, excluded, expected));
            assertThat(actual.nextIndex(Integer.MAX_VALUE)).isEqualTo(expected.nextIndex(Integer.MAX_VALUE));
            if (decision instanceof PolicyDecision.Chosen(var choice)) {
                excluded = Set.of(choice);
            }
        }
    }

    @Test
    void selectorBehaviorIsPinned() {
        assertThat(PinnedDecisions.hashOf(BaselinePolicies.SELECTOR.policy()))
                .isEqualTo("11123137fbdd3ce781929025fdadcf0ad281eca4d06b7b279e4540dd2fd8ff61");
    }
}
