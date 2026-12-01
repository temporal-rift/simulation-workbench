package io.github.temporalrift.workbench.analysis.domain.scoring;

import java.util.List;

/**
 * How a re-scored race ranks the seats: by the highest total of the era scores, or by era placement, where each
 * era's positive scores are ranked and the places award match points.
 *
 * @param awards the match points of the places from first, non-increasing; used only by era placement
 */
public record Standings(Format format, List<Integer> awards) {

    public static final Standings TOTAL = new Standings(Format.TOTAL, List.of(2, 1));

    public Standings {
        awards = List.copyOf(awards);
    }

    public boolean placement() {
        return format == Format.ERA_PLACEMENT;
    }

    public enum Format {
        TOTAL,
        ERA_PLACEMENT
    }
}
