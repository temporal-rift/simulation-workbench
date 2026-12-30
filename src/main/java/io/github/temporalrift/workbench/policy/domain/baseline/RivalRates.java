package io.github.temporalrift.workbench.policy.domain.baseline;

/**
 * Percentage of submitted Push or Swing cards and Suppress cards, by action round and previous
 * public shifter signal. Each group includes 100 observations at the pooled round frequencies.
 * The remainder includes disruption and inaction. These rates predict choices, not settlement.
 */
record RivalRates(int support, int suppress) {
    private static final RivalRates[] AFTER_SHIFT = {new RivalRates(90, 6), new RivalRates(76, 2), new RivalRates(59, 9)
    };
    private static final RivalRates[] AFTER_OTHER = {new RivalRates(85, 8), new RivalRates(91, 1), new RivalRates(96, 1)
    };

    static RivalRates forRound(int round, boolean shifted) {
        return (shifted ? AFTER_SHIFT : AFTER_OTHER)[round - 1];
    }

    boolean shifter(int draw) {
        return draw < support + suppress;
    }
}
