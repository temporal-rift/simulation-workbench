package io.github.temporalrift.workbench.fidelity.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import io.github.temporalrift.workbench.experiment.VariantRulesFixtures;
import io.github.temporalrift.workbench.experiment.domain.rules.ParameterSpace;
import io.github.temporalrift.workbench.experiment.domain.rules.ParameterSpace.Parameter;
import io.github.temporalrift.workbench.experiment.domain.rules.VariantMaterializer;
import io.github.temporalrift.workbench.fidelity.infrastructure.adapter.out.configuration.ConfiguredEdgeVariants;
import io.github.temporalrift.workbench.shared.rules.ParameterValue;

/** The one set of edge variants validates against the served parameter space and overrides every parameter of it. */
class FidelityEdgeVariantsTest {

    private static final String EVENTS_3 = "game.rules.events-per-era.3";
    private static final String CONTEST = "game.rules.paradox.detonate-contests-stabilize";

    private final EdgeVariantCatalog catalog = ConfiguredEdgeVariants.load(new ObjectMapper());
    private final ParameterSpace space = VariantRulesFixtures.spaces().all().getFirst();

    @Test
    void oneSetIsShippedForTheServedSpace() {
        assertThat(catalog.all()).hasSize(1);
        assertThat(catalog.newest().parameterSpaceVersion()).isEqualTo(space.version());
        assertThat(catalog.forSpace(space.version())).isSameAs(catalog.newest());
    }

    @Test
    void aSpaceWithoutEdgeVariantsIsRefused() {
        var other = space.version() + 1;

        assertThatThrownBy(() -> catalog.forSpace(other))
                .isInstanceOf(NoSuchElementException.class)
                .hasMessageContaining("parameter space " + other);
    }

    @Test
    void theEventCountAndContestSettingsSitAtOppositeExtremes() {
        var variants = catalog.newest();

        assertThat(variants.low())
                .containsEntry(EVENTS_3, ParameterValue.of(new BigDecimal("3")))
                .containsEntry(CONTEST, ParameterValue.of(false));
        assertThat(variants.high())
                .containsEntry(EVENTS_3, ParameterValue.of(new BigDecimal("5")))
                .containsEntry(CONTEST, ParameterValue.of(true));
    }

    @Test
    void bothSetsValidateAgainstTheSpace() {
        var variants = catalog.newest();
        for (var overrides : List.of(variants.low(), variants.high())) {
            var materialized = VariantMaterializer.materialize(VariantRulesFixtures.baseline(), space, overrides);
            assertThat(materialized.rules().digest()).hasSize(64);
        }
    }

    @Test
    void bothSetsOverrideEveryParameterOfTheSpace() {
        var variants = catalog.newest();
        var keys = space.parameters().stream().map(Parameter::key).collect(Collectors.toSet());

        assertThat(variants.low().keySet()).isEqualTo(keys);
        assertThat(variants.high().keySet()).isEqualTo(keys);
    }

    @Test
    void anEmptyCatalogAndAnAmbiguousOneAreRefused() {
        var variants = new EdgeVariants(1, new TreeMap<>(), new TreeMap<>());

        var none = List.<EdgeVariants>of();
        var twice = List.of(variants, variants);

        assertThatThrownBy(() -> new EdgeVariantCatalog(none)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EdgeVariantCatalog(twice))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("parameter space 1");
    }
}
