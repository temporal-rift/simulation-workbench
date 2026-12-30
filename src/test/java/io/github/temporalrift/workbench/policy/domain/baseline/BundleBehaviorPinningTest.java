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
    void anticipationDecidesAsRecorded() {
        assertThat(PinnedDecisions.reversalHash(BaselinePolicies.ANTICIPATION.policy()))
                .isEqualTo("5da405429c12be81eb0aa4313e07783f9656fc1bc40129b95355544599484872");
        assertThat(PinnedDecisions.revisionistsOnlyHash(BaselinePolicies.ANTICIPATION.policy()))
                .isEqualTo(PinnedDecisions.revisionistsOnlyHash(BaselinePolicies.MONTE_CARLO.policy()));
    }

    @Test
    void forecastDecidesAsRecorded() {
        assertThat(PinnedDecisions.reversalHash(BaselinePolicies.MONTE_CARLO.policy()))
                .isEqualTo("3b132de88f290cbccfdc1fff01f4623acce5aa81f2c487e4e5963a124ea02544");
    }

    @Test
    void reversalDecidesAsRecorded() {
        assertThat(PinnedDecisions.reversalHash(BaselinePolicies.REVERSAL.policy()))
                .isEqualTo("ca1051df64fbf1ff6180f509b8dec943431441f69c36b58fca53dcafc7d5c98b");
    }

    @Test
    void utilityDecidesAsRecorded() {
        assertPinned(
                BaselinePolicies.FACTION_UTILITY_ID,
                BaselinePolicies.FACTION_UTILITY.policy(),
                "99e9f56fb1e07358f0a67716022ae25205848d11a60e062e9ab08adf11c5c524");
    }

    @Test
    void specialistDecidesAsRecorded() {
        assertPinned(
                BaselinePolicies.SPECIALIST_ID,
                BaselinePolicies.SPECIALIST.policy(),
                "ac33a970f388f96446ac26090b5e87d4835ac77384f0f5334f8ec395ab065193");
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
