package io.github.temporalrift.workbench.analysis.domain.port.out;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import io.github.temporalrift.workbench.analysis.domain.comparison.ExperimentDefinition;

/** Frozen experiments as analysis compares and attributes them. */
public interface ExperimentDefinitions {

    Optional<FrozenExperiment> find(UUID experimentId);

    /** Variant labels whose effective rules use era placement. */
    Set<String> placementVariants(UUID experimentId, Set<String> variantLabels);

    /** A frozen experiment's manifest digest and gameplay definition. */
    record FrozenExperiment(String manifestDigest, ExperimentDefinition definition) {}
}
