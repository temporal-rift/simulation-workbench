package io.github.temporalrift.workbench.analysis.domain.scoring;

import java.util.List;

/**
 * The rules that turn score reasons into points and decide the race: flat points per reason, escalations whose
 * points grow within a run, the era after which the race is judged and, for re-scoring, the standings, the
 * exclusive credit groups and a floor for each priced seat-era.
 *
 * @param minimumEraScore the least a priced seat-era scores, or {@code null} for no floor
 */
public record ScoringEngine(
        int maxEras,
        List<ReasonPoints> reasonPoints,
        List<Escalation> escalations,
        Standings standings,
        List<ExclusiveGroup> exclusiveGroups,
        Integer minimumEraScore) {

    public ScoringEngine {
        reasonPoints = List.copyOf(reasonPoints);
        escalations = List.copyOf(escalations);
        standings = standings == null ? Standings.TOTAL : standings;
        exclusiveGroups = exclusiveGroups == null ? List.of() : List.copyOf(exclusiveGroups);
    }

    public ScoringEngine(int maxEras, List<ReasonPoints> reasonPoints, List<Escalation> escalations) {
        this(maxEras, reasonPoints, escalations, Standings.TOTAL, List.of(), null);
    }

    /** The same engine with other prices; the standings, groups and floor stay. */
    public ScoringEngine withPrices(List<ReasonPoints> reasonPoints, List<Escalation> escalations) {
        return new ScoringEngine(maxEras, reasonPoints, escalations, standings, exclusiveGroups, minimumEraScore);
    }

    /** Whether the engine uses anything only re-scoring supports. */
    public boolean rescoringOnly() {
        return standings.placement() || !exclusiveGroups.isEmpty() || minimumEraScore != null;
    }
}
