package io.github.temporalrift.workbench.policy.domain.baseline;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.policy.PolicyFixtures;
import io.github.temporalrift.workbench.policy.domain.decision.BotPolicy;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyDecision;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow.ActionRound;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial.Forecast;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial.ReservationOption;
import io.github.temporalrift.workbench.policy.domain.observation.TargetShape;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.game.SpecialAction;

/**
 * Pins what each baseline bundle decides over {@link PinnedDecisions}. When a hash here fails, the behavior of the
 * bundle changed: bump its revision in {@code BaselinePolicies} and record the new hash here in the same commit. A
 * layer shared by {@code faction-greedy} and {@code faction-spread} moves both hashes, so both revisions are bumped.
 */
class BundleBehaviorPinningTest {
    @Test
    void reservationBundlesKeepTheirLowAndHighExposureDecisions() {
        var favorite = new Target.Reservation(PolicyFixtures.EVENT_A, 1);
        var alternative = new Target.Reservation(PolicyFixtures.EVENT_B, 0);
        assertReservations("reserve-conservative", alternative, alternative);
        assertReservations("reserve-adaptive", favorite, alternative);
        assertReservations("reserve-decline", null, null);
    }

    private static void assertReservations(String id, Target lowRisk, Target highRisk) {
        var policy = BaselinePolicies.find(id).orElseThrow().policy();
        var forecast = new Forecast(
                false,
                false,
                false,
                List.of(
                        new ReservationOption(PolicyFixtures.EVENT_A, 0, 40),
                        new ReservationOption(PolicyFixtures.EVENT_A, 1, 60),
                        new ReservationOption(PolicyFixtures.EVENT_B, 0, 50),
                        new ReservationOption(PolicyFixtures.EVENT_B, 1, 50)));
        var offer = new PlayableSpecial(SpecialAction.FORESIGHT, TargetShape.EVENT_OUTCOME, null, forecast);
        var round = new ActionRound(1, 2, List.of(), List.of(), List.of(offer));
        for (int rivals : List.of(2, 3)) {
            var view = new EntitledObservation(
                    0, Faction.PROPHETS, List.of(), PolicyFixtures.players().subList(0, rivals), round);
            var target = rivals == 2 ? lowRisk : highRisk;
            var special = target == null ? null : new Candidate.PlaySpecial(SpecialAction.FORESIGHT, target);
            var expected = new PolicyDecision.Chosen(new Candidate.RoundPlan(null, special));
            assertThat(policy.decide(view, Set.of(), PolicyEntropy.derive(47, 0, round.ref(), 0)))
                    .as("%s with %s rivals", id, rivals)
                    .isEqualTo(expected);
        }
    }

    @Test
    void revisionistPlannerKeepsItsRoundDecisions() {
        assertThat(PinnedDecisions.reversalHash(BaselinePolicies.find("revisionist-rounds")
                        .orElseThrow()
                        .policy()))
                .isEqualTo("8371c35c9f79bf24296608f37f83c9d812028541f7deba34f2eeeb547340f8ed");
    }

    @Test
    void utilityThreadDecidesAsRecorded() {
        assertThat(PinnedDecisions.hashOf(BaselinePolicies.UTILITY_THREAD.policy()))
                .isEqualTo("a0b05ce30266833a31b09c1d2fad0017bb5dee8800633e26187c350cec3f78d3");
    }

    @Test
    void anticipationDecidesAsRecorded() {
        assertThat(PinnedDecisions.reversalHash(BaselinePolicies.ANTICIPATION.policy()))
                .isEqualTo("19a7fce4fbead4a6997edb5dba6d14adefdab5a5e72eccc3c1f5f73a71a30b5f");
        assertThat(PinnedDecisions.revisionistsOnlyHash(BaselinePolicies.ANTICIPATION.policy()))
                .isEqualTo(PinnedDecisions.revisionistsOnlyHash(BaselinePolicies.MONTE_CARLO.policy()));
    }

    @Test
    void forecastDecidesAsRecorded() {
        assertThat(PinnedDecisions.reversalHash(BaselinePolicies.MONTE_CARLO.policy()))
                .isEqualTo("94241ab30e3f0baec6b0b1d6ac789575a7297f9cc41cc07e70c758f7e776d879");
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

    private static final String RANDOM = "bd36ac3bbc1685188460b0fbddcf01d4caa1c40792ffe353d2e183578261b813";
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
