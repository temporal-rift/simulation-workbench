package io.github.temporalrift.workbench.experiment.application.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import io.github.temporalrift.workbench.experiment.BaselineRulesCatalog;
import io.github.temporalrift.workbench.experiment.EffectiveRules;
import io.github.temporalrift.workbench.experiment.ExperimentFactory;
import io.github.temporalrift.workbench.experiment.ExperimentRefusedException;
import io.github.temporalrift.workbench.experiment.VariantRulesFixtures;
import io.github.temporalrift.workbench.experiment.application.port.in.CreateExperimentUseCase;
import io.github.temporalrift.workbench.experiment.application.query.GetParameterAxesQueryHandler;
import io.github.temporalrift.workbench.experiment.application.query.ParameterSpaceQueryHandler;
import io.github.temporalrift.workbench.experiment.application.query.PreviewVariantRulesQueryHandler;
import io.github.temporalrift.workbench.experiment.domain.ExperimentErrorCode;
import io.github.temporalrift.workbench.experiment.domain.ExperimentValidationException;
import io.github.temporalrift.workbench.experiment.domain.IdempotencyConflictException;
import io.github.temporalrift.workbench.experiment.domain.rules.ParameterSpace;
import io.github.temporalrift.workbench.experiment.domain.rules.VariantRules;
import io.github.temporalrift.workbench.shared.rules.ParameterValue;

class ExperimentFactoryServiceTest {

    private final CreateExperimentUseCase create = mock(CreateExperimentUseCase.class);
    private final ExperimentFactoryService factory = new ExperimentFactoryService(
            new PreviewVariantRulesQueryHandler(VariantRulesFixtures.variantRules()),
            new GetParameterAxesQueryHandler(VariantRulesFixtures.variantRules()),
            create,
            new ParameterSpaceQueryHandler(VariantRulesFixtures.spaces()));

    @Test
    void theNewestParameterSpaceVersionIsTheHighestServed() {
        var served = VariantRulesFixtures.spaces().all().stream()
                .mapToInt(ParameterSpace::version)
                .max()
                .orElseThrow();

        assertThat(factory.newestParameterSpaceVersion()).isEqualTo(served);
    }

    @Test
    void aVariantPreviewNamesItsDigestAndTheOverridesFreezingWouldStore() {
        var baseline = factory.previewVariant(
                VariantRulesFixtures.ARTIFACT_DIGEST, VariantRulesFixtures.SPACE_VERSION, Map.of());
        var changed = factory.previewVariant(
                VariantRulesFixtures.ARTIFACT_DIGEST,
                VariantRulesFixtures.SPACE_VERSION,
                Map.of("game.rules.seal-max-uses-per-game", ParameterValue.of(BigDecimal.valueOf(3))));

        assertThat(baseline.overrides()).isEmpty();
        assertThat(changed.overrides()).containsOnlyKeys("game.rules.seal-max-uses-per-game");
        assertThat(changed.effectiveRulesDigest()).isNotEqualTo(baseline.effectiveRulesDigest());
    }

    @Test
    void aPreviewOnABaselineThatLacksAKeyOfTheSpaceIsRefusedWithTheUnknownBaselineReason() {
        var mapper = new ObjectMapper();
        var document = (ObjectNode) mapper.readTree(VariantRulesFixtures.baselineText());
        ((ObjectNode) document.get("properties")).remove("game.rules.annihilate-earliest-round");
        var withoutTheKey = new ExperimentFactoryService(
                new PreviewVariantRulesQueryHandler(new VariantRules(
                        VariantRulesFixtures.spaces(),
                        VariantRulesFixtures.catalogOf(new BaselineRulesCatalog.Baseline(
                                document.toString(), EffectiveRules.parse(document))))),
                new GetParameterAxesQueryHandler(VariantRulesFixtures.variantRules()),
                create,
                new ParameterSpaceQueryHandler(VariantRulesFixtures.spaces()));
        var overrides = Map.of("game.rules.seal-max-uses-per-game", ParameterValue.of(BigDecimal.valueOf(3)));

        assertThatThrownBy(() -> withoutTheKey.previewVariant(
                        VariantRulesFixtures.ARTIFACT_DIGEST, VariantRulesFixtures.SPACE_VERSION, overrides))
                .isInstanceOfSatisfying(ExperimentRefusedException.class, e -> {
                    assertThat(e.reason()).isEqualTo("UNKNOWN_BASELINE");
                    assertThat(e).hasMessageContaining("game.rules.annihilate-earliest-round");
                });
    }

    @Test
    void theParameterAxesAreInKeyOrderWithTheBaselineValues() {
        var axes = factory.parameterAxes(VariantRulesFixtures.ARTIFACT_DIGEST, VariantRulesFixtures.SPACE_VERSION);

        assertThat(axes).isNotEmpty();
        assertThat(axes).extracting(ExperimentFactory.ParameterAxis::key).isSorted();
        assertThat(axes)
                .filteredOn(axis -> axis.key().equals("game.rules.seal-max-uses-per-game"))
                .singleElement()
                .satisfies(axis -> assertThat(((ExperimentFactory.NumberAxis) axis).baseline())
                        .isBetween(
                                ((ExperimentFactory.NumberAxis) axis).min(),
                                ((ExperimentFactory.NumberAxis) axis).max()));
    }

    @Test
    void parameterAxesOfAnUnknownBaselineAreRefused() {
        var unknown = "f".repeat(64);

        assertThatThrownBy(() -> factory.parameterAxes(unknown, VariantRulesFixtures.SPACE_VERSION))
                .isInstanceOf(ExperimentRefusedException.class);
    }

    @Test
    void anOverrideOutsideTheParameterSpaceIsRefused() {
        var outOfRange = Map.of("game.rules.seal-max-uses-per-game", ParameterValue.of(BigDecimal.TEN));
        assertThatThrownBy(() -> factory.previewVariant(
                        VariantRulesFixtures.ARTIFACT_DIGEST, VariantRulesFixtures.SPACE_VERSION, outOfRange))
                .isInstanceOf(ExperimentRefusedException.class);
    }

    @Test
    void freezingReturnsTheExperimentTheUseCaseCreated() {
        var experiment = UUID.randomUUID();
        var manifest = new ObjectMapper().createObjectNode();
        when(create.handle(any()))
                .thenReturn(new CreateExperimentUseCase.Result(experiment, manifest, "d".repeat(64), "now"));

        assertThat(factory.freeze(UUID.randomUUID(), manifest)).isEqualTo(experiment);
    }

    @Test
    void aRefusedManifestOrAReusedKeyIsRefused() {
        var manifest = new ObjectMapper().createObjectNode();
        when(create.handle(any()))
                .thenThrow(new ExperimentValidationException(ExperimentErrorCode.INVALID_EXPERIMENT, "no"))
                .thenThrow(new IdempotencyConflictException("reused"));

        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        assertThatThrownBy(() -> factory.freeze(first, manifest))
                .isInstanceOf(ExperimentRefusedException.class)
                .hasMessage("no");
        assertThatThrownBy(() -> factory.freeze(second, manifest))
                .isInstanceOf(ExperimentRefusedException.class)
                .hasMessage("reused");
    }
}
