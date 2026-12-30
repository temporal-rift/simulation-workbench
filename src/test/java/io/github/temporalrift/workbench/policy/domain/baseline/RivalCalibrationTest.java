package io.github.temporalrift.workbench.policy.domain.baseline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Opposing Greedy and Spread seats. Seeds 93001 and 93002 supply the fit, 93003 the holdout.
 * Count submitted Push and Swing cards as support, even if subsequently cancelled.
 */
class RivalCalibrationTest {
    private record Counts(int round, boolean shifted, int fit, int support, int suppress, int held, int positives) {
        double squaredError(double probability) {
            double miss = 1 - probability;
            return positives * miss * miss + (held - positives) * probability * probability;
        }
    }

    private static final List<Counts> GROUPS = List.of(
            new Counts(1, false, 1225, 1031, 100, 987, 947),
            new Counts(1, true, 2935, 2657, 184, 1093, 973),
            new Counts(2, false, 188, 184, 0, 80, 80),
            new Counts(2, true, 3972, 3030, 64, 2000, 1730),
            new Counts(3, false, 882, 880, 0, 194, 194),
            new Counts(3, true, 3278, 1926, 288, 1886, 728));

    @Test
    void ratesPoolOneHundredChoicesAtTheRoundAverage() {
        for (var group : GROUPS) {
            var peers =
                    GROUPS.stream().filter(row -> row.round() == group.round()).toList();
            double total = peers.stream().mapToInt(Counts::fit).sum();
            double support = peers.stream().mapToInt(Counts::support).sum() / total;
            double suppress = peers.stream().mapToInt(Counts::suppress).sum() / total;
            var rates = RivalRates.forRound(group.round(), group.shifted());
            assertThat(rates.support()).isEqualTo(percent(group.fit(), group.support(), support));
            assertThat(rates.suppress()).isEqualTo(percent(group.fit(), group.suppress(), suppress));
        }
    }

    private static int percent(int size, int count, double pooled) {
        return (int) Math.round(100 * (count + 100 * pooled) / (size + 100));
    }

    @Test
    void heldOutSupportPredictionsImproveOnThePreviousModel() {
        int held = GROUPS.stream().mapToInt(Counts::held).sum();
        double previous = 0;
        double calibrated = 0;
        for (var group : GROUPS) {
            previous += group.squaredError(group.shifted() ? 0.80 : 0.55);
            var rates = RivalRates.forRound(group.round(), group.shifted());
            calibrated += group.squaredError(rates.support() / 100.0);
        }
        assertThat(held).isEqualTo(6240);
        assertThat(previous / held).isCloseTo(0.222326, within(0.000001));
        assertThat(calibrated / held).isCloseTo(0.150508, within(0.000001)).isLessThan(previous / held);
    }
}
