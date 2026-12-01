package io.github.temporalrift.workbench.analysis.domain.statistics;

import java.util.Arrays;
import java.util.function.Supplier;

import io.github.temporalrift.workbench.shared.random.SplitMix64;

/**
 * Resampling plans over a cohort's independent blocks, generated one at a time. Each of the {@code resamples} plans
 * draws as many blocks as the cohort has, with replacement, from the same stream, so a request with many seed blocks
 * and many resamples keeps one plan in memory instead of all of them, and every statistic computed in the same pass
 * sees the same draws.
 */
public final class ResampledBlocks {

    private final int blocks;
    private final int resamples;
    private final Supplier<SplitMix64> stream;

    /** @param stream starts the draws; it is asked for a fresh stream each time the plans are generated */
    public ResampledBlocks(int blocks, int resamples, Supplier<SplitMix64> stream) {
        this.blocks = blocks;
        this.resamples = resamples;
        this.stream = stream;
    }

    public int resamples() {
        return resamples;
    }

    /** Receives each plan: how many times each block is drawn. The array is reused, so keep nothing of it. */
    @FunctionalInterface
    public interface PlanConsumer {
        void accept(int resample, int[] plan);
    }

    public void forEach(PlanConsumer consumer) {
        var draws = stream.get();
        var plan = new int[blocks];
        for (var resample = 0; resample < resamples; resample++) {
            Arrays.fill(plan, 0);
            for (var draw = 0; draw < blocks; draw++) {
                plan[draws.nextInt(blocks)]++;
            }
            consumer.accept(resample, plan);
        }
    }
}
