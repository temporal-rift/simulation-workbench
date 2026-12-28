package io.github.temporalrift.workbench.experiment.domain.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.experiment.EffectiveRules;
import io.github.temporalrift.workbench.experiment.VariantRulesFixtures;
import io.github.temporalrift.workbench.experiment.domain.rules.ParameterSpace.NumberParameter;

/** The parameter spaces the workbench serves: the settings, baselines and ranges of each. */
class ParameterSpaceTest {

    /** The document the lanes serve; the space's baselines are checked against it as it is. */
    private static final EffectiveRules BASELINE = VariantRulesFixtures.baseline();

    private final ParameterSpace space = VariantRulesFixtures.spaces().all().getFirst();

    private static BigDecimal n(String value) {
        return new BigDecimal(value);
    }

    @Test
    void exactlyOneSpaceIsServedAtTheCurrentRevision() {
        var spaces = VariantRulesFixtures.spaces();

        assertThat(spaces.all())
                .extracting(ParameterSpace::version)
                .containsExactly(VariantRulesFixtures.SPACE_VERSION);
        assertThat(spaces.find(1)).isEmpty();
        assertThat(spaces.find(space.version())).map(ParameterSpace::version).contains(space.version());
        assertThat(spaces.find(space.version() + 1)).isEmpty();
    }

    @Test
    void theCatalogExcludesRetiredSettings() {
        assertThat(space.parameters())
                .extracting(ParameterSpace.Parameter::key)
                .noneMatch(key -> key.startsWith("game.rules.scoring.")
                        || key.startsWith("game.rules.victory.")
                        || key.startsWith("game.rules.standings.")
                        || key.equals("game.rules.win-score-threshold"));
        assertThat(space.parameter("game.rules.probability.objective-mark-thread-shift"))
                .contains(new NumberParameter(
                        "game.rules.probability.objective-mark-thread-shift",
                        List.of("timeline-service"),
                        n("5"),
                        n("5"),
                        n("15"),
                        n("5")));
    }

    @Test
    void everyParametersBaselineIsTheValueTheLanesServe() {
        space.parameters()
                .forEach(parameter -> assertThat(BASELINE.value(parameter.key()))
                        .as(parameter.key())
                        .isEqualTo(parameter.baselineValue()));
    }
}
