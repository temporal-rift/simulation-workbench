package io.github.temporalrift.workbench.analysis.domain.statistics;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.shared.random.SplitMix64;

class ResampledBlocksTest {

    private static List<List<Integer>> draw(ResampledBlocks plans) {
        var drawn = new ArrayList<List<Integer>>();
        plans.forEach((resample, plan) ->
                drawn.add(java.util.Arrays.stream(plan).boxed().toList()));
        return drawn;
    }

    @Test
    void everyPlanDrawsAsManyBlocksAsTheCohortHasAndTheSameStreamReplaysTheSamePlans() {
        var plans = new ResampledBlocks(7, 500, () -> SplitMix64.seededBy("test", "1"));

        var first = draw(plans);
        var again = draw(plans);

        assertThat(first)
                .hasSize(500)
                .isEqualTo(again)
                .allSatisfy(plan -> assertThat(
                                plan.stream().mapToInt(Integer::intValue).sum())
                        .isEqualTo(7));
    }

    @Test
    void anotherStreamDrawsOtherPlans() {
        var one = draw(new ResampledBlocks(7, 100, () -> SplitMix64.seededBy("test", "1")));
        var other = draw(new ResampledBlocks(7, 100, () -> SplitMix64.seededBy("test", "2")));

        assertThat(one).isNotEqualTo(other);
    }
}
