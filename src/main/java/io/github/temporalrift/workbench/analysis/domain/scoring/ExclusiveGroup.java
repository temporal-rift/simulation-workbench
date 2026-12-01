package io.github.temporalrift.workbench.analysis.domain.scoring;

import java.util.List;

/**
 * Reasons that credit once per seat-era: only the first listed reason that occurred scores, a single time at its
 * flat points, and every other occurrence of the group scores zero.
 *
 * @param reasons in priority order
 */
public record ExclusiveGroup(String name, List<String> reasons) {

    public ExclusiveGroup {
        reasons = List.copyOf(reasons);
    }
}
