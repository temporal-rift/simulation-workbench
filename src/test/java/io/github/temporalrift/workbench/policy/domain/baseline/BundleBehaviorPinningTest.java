package io.github.temporalrift.workbench.policy.domain.baseline;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.policy.domain.decision.BotPolicy;

/**
 * Pins what each baseline bundle decides over {@link PinnedDecisions}. When a hash here fails, the behavior of the
 * bundle changed: bump its revision in {@code BaselinePolicies} and record the new hash here in the same commit. A
 * layer shared by {@code faction-greedy} and {@code faction-spread} moves both hashes, so both revisions are bumped.
 */
class BundleBehaviorPinningTest {
    @Test
    void utilityDecidesAsRecorded() {
        assertPinned(
                BaselinePolicies.FACTION_UTILITY_ID,
                BaselinePolicies.FACTION_UTILITY.policy(),
                "1766e3bdbd9d4d58018be6ffe1fdc5fc629962107d7e6e4f4612689f40864b8c");
    }

    private static final String RANDOM = "9a5dbce2634bbfbdfa72f54df9ae9e1eb50996aef81be7e8b10f5b016bb2dece";
    private static final String FACTION_GREEDY = "4854890bba7076515fb4eccc09069be6f98a6bdda0dc92b156ada1e9a5d812fc";
    private static final String FACTION_SPREAD = "56f8664252cf2fdbd7dc7e1aa285aad42fa35ae4a9963863598179f414db8bac";

    @Test
    void theCorpusKeepsItsSize() {
        assertThat(PinnedDecisions.corpus()).hasSize(PinnedDecisions.OBSERVATIONS);
    }

    @Test
    void theHashOfOnePolicyIsTheSameAcrossRuns() {
        var policy = BaselinePolicies.RANDOM.policy();

        assertThat(PinnedDecisions.hashOf(policy)).isEqualTo(PinnedDecisions.hashOf(policy));
    }

    @Test
    void randomDecidesAsRecorded() {
        assertPinned(BaselinePolicies.RANDOM_ID, BaselinePolicies.RANDOM.policy(), RANDOM);
    }

    @Test
    void factionGreedyDecidesAsRecorded() {
        assertPinned(BaselinePolicies.FACTION_GREEDY_ID, BaselinePolicies.FACTION_GREEDY.policy(), FACTION_GREEDY);
    }

    @Test
    void factionSpreadDecidesAsRecorded() {
        assertPinned(BaselinePolicies.FACTION_SPREAD_ID, BaselinePolicies.FACTION_SPREAD.policy(), FACTION_SPREAD);
    }

    private static void assertPinned(String id, BotPolicy policy, String recorded) {
        assertThat(PinnedDecisions.hashOf(policy))
                .as(
                        "%s decided differently over the pinned observations: bump its revision in BaselinePolicies and"
                                + " record this hash",
                        id)
                .isEqualTo(recorded);
    }
}
