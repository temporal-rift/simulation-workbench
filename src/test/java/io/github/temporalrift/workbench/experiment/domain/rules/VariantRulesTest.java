package io.github.temporalrift.workbench.experiment.domain.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import io.github.temporalrift.workbench.experiment.BaselineRulesCatalog;
import io.github.temporalrift.workbench.experiment.EffectiveRules;
import io.github.temporalrift.workbench.experiment.ExperimentManifests;
import io.github.temporalrift.workbench.experiment.VariantRulesFixtures;
import io.github.temporalrift.workbench.experiment.domain.ExperimentErrorCode;
import io.github.temporalrift.workbench.experiment.domain.ExperimentValidationException;
import io.github.temporalrift.workbench.experiment.domain.ManifestDigest;
import io.github.temporalrift.workbench.experiment.domain.ParameterSpaceNotFoundException;
import io.github.temporalrift.workbench.experiment.domain.VariantRulesReason;
import io.github.temporalrift.workbench.shared.rules.ParameterValue;

class VariantRulesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String THRESHOLD = "game.rules.win-score-threshold";
    private static final String PUSH_II = "game.rules.probability.push-shift.II";

    private final VariantRules rules = VariantRulesFixtures.variantRules();
    private final EffectiveRules baseline = VariantRulesFixtures.baseline();

    /** A manifest of two variants over the baseline: the first without overrides, the second with the given ones. */
    private ObjectNode manifest(String overridesJson) {
        return VariantRulesFixtures.manifest(
                VariantRulesFixtures.variant("baseline", baseline.digest(), "{}"),
                VariantRulesFixtures.variant("candidate", digestWith(overridesJson), overridesJson));
    }

    private String digestWith(String overridesJson) {
        var overrides = new java.util.TreeMap<String, ParameterValue>();
        MAPPER.readTree(overridesJson)
                .properties()
                .forEach(e -> overrides.put(e.getKey(), ParameterValue.of(e.getValue())));
        return overrides.isEmpty()
                ? baseline.digest()
                : rules.preview(VariantRulesFixtures.ARTIFACT_DIGEST, VariantRulesFixtures.SPACE_VERSION, overrides)
                        .digest();
    }

    private static JsonNode variantAt(VariantRules.Frozen frozen, int index) {
        return frozen.manifest().get("variants").get(index);
    }

    @Test
    void overridesEqualToTheBaselineAreDroppedWhenFreezing() {
        var frozen = rules.freeze(manifest("{\"" + THRESHOLD + "\": 20}"));

        assertThat(variantAt(frozen, 1).has("overrides")).isFalse();
        assertThat(variantAt(frozen, 1).has("parameterSpaceVersion")).isFalse();
        assertThat(variantAt(frozen, 1).get("effectiveRulesDigest").asString()).isEqualTo(baseline.digest());
    }

    @Test
    void overridesAreFrozenSortedWithNormalisedNumbers() {
        var frozen = rules.freeze(manifest("{\"" + THRESHOLD + "\": 22, \"" + PUSH_II + "\": 25.0}"));

        var overrides = variantAt(frozen, 1).get("overrides");
        assertThat(overrides.propertyNames()).containsExactly(PUSH_II, THRESHOLD);
        assertThat(overrides).hasToString("{\"" + PUSH_II + "\":25,\"" + THRESHOLD + "\":22}");
        assertThat(variantAt(frozen, 1).get("parameterSpaceVersion").asInt())
                .isEqualTo(VariantRulesFixtures.SPACE_VERSION);
    }

    @Test
    void variantsMeaningTheSameRulesFreezeTheSameBytesWhateverTheOrder() {
        var forward = rules.freeze(manifest("{\"" + THRESHOLD + "\": 22, \"" + PUSH_II + "\": 25}"));
        var reverse = rules.freeze(manifest("{\"" + PUSH_II + "\": 25, \"" + THRESHOLD + "\": 22}"));

        assertThat(variantAt(reverse, 1)).isEqualTo(variantAt(forward, 1));
        assertThat(ManifestDigest.sha256Hex(reverse.manifest()))
                .isEqualTo(ManifestDigest.sha256Hex(forward.manifest()));
    }

    @Test
    void theFrozenVariantCarriesTheDigestOfItsMaterialisedRules() {
        var frozen = rules.freeze(manifest("{\"" + PUSH_II + "\": 25}"));

        var overrides = VariantRules.overridesOf(variantAt(frozen, 1));
        var materialised = rules.frozenRules(baseline, variantAt(frozen, 1));
        assertThat(materialised.digest())
                .isEqualTo(variantAt(frozen, 1).get("effectiveRulesDigest").asString())
                .isNotEqualTo(baseline.digest());
        assertThat(overrides).containsOnlyKeys(PUSH_II);
    }

    @Test
    void aFrozenVariantOnAnOldSpaceReportsTheUnavailableRevision() {
        var frozen = rules.freeze(manifest("{\"" + PUSH_II + "\": 25}"));
        var variant = (ObjectNode) variantAt(frozen, 1);
        variant.put("parameterSpaceVersion", VariantRulesFixtures.SPACE_VERSION - 1);

        assertThatThrownBy(() -> rules.frozenRules(baseline, variant))
                .isInstanceOf(ParameterSpaceNotFoundException.class)
                .hasMessageContaining(Integer.toString(VariantRulesFixtures.SPACE_VERSION - 1));
    }

    @Test
    void aFrozenVariantWithoutOverridesIsServedAsItsBaseline() {
        var frozen = rules.freeze(manifest("{\"" + PUSH_II + "\": 25}"));

        assertThat(rules.frozenRules(baseline, variantAt(frozen, 0))).isSameAs(baseline);
    }

    @Test
    void theBaselineDocumentsOfTheVariantsAreRetainedOnce() {
        var frozen = rules.freeze(manifest("{\"" + PUSH_II + "\": 25}"));

        assertThat(frozen.baselineDocuments())
                .containsOnlyKeys(VariantRulesFixtures.ARTIFACT_DIGEST)
                .containsValue(VariantRulesFixtures.baselineText());
    }

    @Test
    void aSuppliedDigestThatDiffersIsAMismatch() {
        var manifest = manifest("{\"" + PUSH_II + "\": 25}");
        ((ObjectNode) manifest.get("variants").get(1)).put("effectiveRulesDigest", "f".repeat(64));

        assertThatThrownBy(() -> rules.freeze(manifest))
                .isInstanceOfSatisfying(ExperimentValidationException.class, e -> {
                    assertThat(e.code()).isEqualTo(ExperimentErrorCode.MANIFEST_MISMATCH);
                    assertThat(e.field()).contains("variants[1].effectiveRulesDigest");
                });
    }

    @Test
    void aVariantWithoutOverridesMustCarryTheDigestOfItsBaseline() {
        var manifest = manifest("{}");
        ((ObjectNode) manifest.get("variants").get(0)).put("effectiveRulesDigest", "f".repeat(64));

        assertThatThrownBy(() -> rules.freeze(manifest))
                .isInstanceOfSatisfying(
                        ExperimentValidationException.class,
                        e -> assertThat(e.field()).contains("variants[0].effectiveRulesDigest"));
    }

    @Test
    void aRefusedValueIsReportedAtItsPathInTheManifest() {
        var manifest = manifest("{\"" + THRESHOLD + "\": 22}");
        ((ObjectNode) manifest.get("variants").get(1)).set("overrides", MAPPER.readTree("{\"" + THRESHOLD + "\": 27}"));

        assertThatThrownBy(() -> rules.freeze(manifest))
                .isInstanceOfSatisfying(ExperimentValidationException.class, e -> {
                    assertThat(e.code()).isEqualTo(ExperimentErrorCode.INVALID_EXPERIMENT);
                    assertThat(e.reason()).contains(VariantRulesReason.OUT_OF_RANGE);
                    assertThat(e.field()).contains("variants[1].overrides." + THRESHOLD);
                });
    }

    @Test
    void theFirstRefusedVariantIsReported() {
        var manifest = manifest("{\"" + THRESHOLD + "\": 22}");
        var variants = (tools.jackson.databind.node.ArrayNode) manifest.get("variants");
        variants.add(VariantRulesFixtures.variant("third", "f".repeat(64), "{\"game.rules.max-eras\": 4}"));
        ((ObjectNode) variants.get(1)).set("overrides", MAPPER.readTree("{\"" + THRESHOLD + "\": 27}"));

        assertThatThrownBy(() -> rules.freeze(manifest))
                .isInstanceOfSatisfying(
                        ExperimentValidationException.class,
                        e -> assertThat(e.field()).contains("variants[1].overrides." + THRESHOLD));
    }

    @Test
    void overridesNeedABaselineSomeLanePublishes() {
        var manifest = manifest("{\"" + PUSH_II + "\": 25}");
        ((ObjectNode) manifest.get("variants").get(1).get("rulesArtifact")).put("digest", "9".repeat(64));

        assertThatThrownBy(() -> rules.freeze(manifest))
                .isInstanceOfSatisfying(ExperimentValidationException.class, e -> {
                    assertThat(e.reason()).contains(VariantRulesReason.UNKNOWN_BASELINE);
                    assertThat(e.field()).contains("variants[1].rulesArtifact.digest");
                });
    }

    @Test
    void aVariantWithoutOverridesNeedsNoPublishedBaseline() {
        var unpublished = ExperimentManifests.valid();

        var frozen = VariantRulesFixtures.withoutBaselines().freeze(unpublished);

        assertThat(frozen.baselineDocuments()).isEmpty();
        assertThat(frozen.manifest()).isEqualTo(unpublished);
    }

    @Test
    void anUnservedParameterSpaceIsRefused() {
        var manifest = manifest("{\"" + PUSH_II + "\": 25}");
        ((ObjectNode) manifest.get("variants").get(1)).put("parameterSpaceVersion", 7);

        assertThatThrownBy(() -> rules.freeze(manifest))
                .isInstanceOfSatisfying(ExperimentValidationException.class, e -> {
                    assertThat(e.reason()).contains(VariantRulesReason.UNKNOWN_PARAMETER_SPACE);
                    assertThat(e.field()).contains("variants[1].parameterSpaceVersion");
                });
    }

    @Test
    void aPreviewIsARefusalOfTheRequestNotOfAnExperiment() {
        var overrides = Map.of(THRESHOLD, ParameterValue.of(new BigDecimal("27")));

        assertThatThrownBy(() -> rules.preview(
                        VariantRulesFixtures.ARTIFACT_DIGEST, VariantRulesFixtures.SPACE_VERSION, overrides))
                .isInstanceOfSatisfying(ExperimentValidationException.class, e -> {
                    assertThat(e.code()).isEqualTo(ExperimentErrorCode.INVALID_REQUEST);
                    assertThat(e.field()).contains("overrides." + THRESHOLD);
                });
    }

    @Test
    void theAxesTypeEachParameterAndCarryTheBaselineValue() {
        var axes = rules.axes(VariantRulesFixtures.ARTIFACT_DIGEST, VariantRulesFixtures.SPACE_VERSION);

        assertThat(axes)
                .hasSize((int) VariantRulesFixtures.spaces().all().getFirst().parameters().stream()
                        .filter(parameter -> !(parameter instanceof ParameterSpace.ListParameter))
                        .count())
                .noneMatch(axis -> axis.key().startsWith("game.rules.standings.awards"))
                .noneMatch(axis -> axis.key().contains("exclusive-credit-groups"))
                .contains(
                        new VariantRules.ChoiceAxis(
                                "game.rules.tapestry.protection",
                                List.of("CONFLICT_STANDS", "ABSORBS", "BLOCKS_ERASURE"),
                                "CONFLICT_STANDS"),
                        new VariantRules.ChoiceAxis(
                                "game.rules.standings.format", List.of("TOTAL", "ERA_PLACEMENT"), "TOTAL"),
                        new VariantRules.NumberAxis(
                                "game.rules.annihilate-earliest-round",
                                new BigDecimal("1"),
                                new BigDecimal("3"),
                                new BigDecimal("1"),
                                new BigDecimal("2")),
                        new VariantRules.BooleanAxis("game.rules.scoring.written-outcome-shields-annihilation", true),
                        new VariantRules.BooleanAxis("game.rules.probability.erased-weight-to-written-outcome", true));
    }

    @Test
    void aBaselineThatLacksThreeKeysOfTheSpaceIsNamedByItsSetting() {
        var document = (tools.jackson.databind.node.ObjectNode)
                new tools.jackson.databind.json.JsonMapper().readTree(VariantRulesFixtures.baselineText());
        var properties = (tools.jackson.databind.node.ObjectNode) document.get("properties");
        properties.remove("game.rules.annihilate-earliest-round");
        properties.remove("game.rules.scoring.written-outcome-shields-annihilation");
        properties.remove("game.rules.probability.erased-weight-to-written-outcome");
        var old = new BaselineRulesCatalog.Baseline(document.toString(), EffectiveRules.parse(document));
        var oldRules = new VariantRules(VariantRulesFixtures.spaces(), VariantRulesFixtures.catalogOf(old));

        assertThat(oldRules.baselineGaps(VariantRulesFixtures.SPACE_VERSION))
                .singleElement()
                .satisfies(gap -> {
                    assertThat(gap.scope()).isEqualTo(VariantRulesFixtures.SCOPE);
                    assertThat(gap.missing())
                            .containsExactly(
                                    "number game.rules.annihilate-earliest-round",
                                    "boolean game.rules.probability.erased-weight-to-written-outcome",
                                    "boolean game.rules.scoring.written-outcome-shields-annihilation");
                });
        assertThat(rules.baselineGaps(VariantRulesFixtures.SPACE_VERSION)).isEmpty();
        assertThat(rules.baselineGaps(99)).isEmpty();
    }

    @Test
    void aPreviewOfABooleanOverrideAppliesItAndRefusesANumberForIt() {
        var key = "game.rules.scoring.written-outcome-shields-annihilation";

        var preview = rules.preview(
                VariantRulesFixtures.ARTIFACT_DIGEST,
                VariantRulesFixtures.SPACE_VERSION,
                Map.of(key, ParameterValue.of(false)));
        var refused = Map.of(key, ParameterValue.of(BigDecimal.ONE));

        assertThat(preview.rules().flag(key)).contains(false);
        assertThat(preview.overrides()).containsExactly(Map.entry(key, ParameterValue.of(false)));
        assertThatThrownBy(() -> rules.preview(
                        VariantRulesFixtures.ARTIFACT_DIGEST, VariantRulesFixtures.SPACE_VERSION, refused))
                .isInstanceOfSatisfying(ExperimentValidationException.class, e -> {
                    assertThat(e.reason()).contains(VariantRulesReason.WRONG_TYPE);
                    assertThat(e.field()).contains("overrides." + key);
                });
    }

    @Test
    void aPreviewOfAnUnknownBaselineNamesTheArtifact() {
        assertThatThrownBy(() -> rules.preview(
                        UUID.randomUUID().toString().replace("-", "").repeat(2),
                        VariantRulesFixtures.SPACE_VERSION,
                        Map.of()))
                .isInstanceOfSatisfying(ExperimentValidationException.class, e -> {
                    assertThat(e.reason()).contains(VariantRulesReason.UNKNOWN_BASELINE);
                    assertThat(e.field()).contains("rulesArtifact.digest");
                });
    }

    @Test
    void aPreviewWithoutOverridesIsTheBaseline() {
        var preview = rules.preview(VariantRulesFixtures.ARTIFACT_DIGEST, VariantRulesFixtures.SPACE_VERSION, Map.of());

        assertThat(preview.digest()).isEqualTo(baseline.digest());
        assertThat(preview.overrides()).isEmpty();
    }

    @Test
    void aFactionBetWindowOfThreeWithAThreadShiftOfTenIsValidOnTheNewestSpace() {
        var preview = rules.preview(
                VariantRulesFixtures.ARTIFACT_DIGEST,
                VariantRulesFixtures.SPACE_VERSION,
                Map.of(
                        "game.rules.faction-bet-latest-round", ParameterValue.of(new BigDecimal("3")),
                        "game.rules.probability.thread-shift", ParameterValue.of(new BigDecimal("10"))));

        assertThat(preview.rules().number("game.rules.faction-bet-latest-round"))
                .hasValueSatisfying(value -> assertThat(value).isEqualByComparingTo("3"));
        assertThat(preview.rules().number("game.rules.probability.thread-shift"))
                .hasValueSatisfying(value -> assertThat(value).isEqualByComparingTo("10"));
    }

    @Test
    void aVariantThatTurnsNormalVictoryOffIsAcceptedAndItsEffectiveRulesCarryFalse() {
        var key = "game.rules.victory.normal-victory";

        var preview = rules.preview(
                VariantRulesFixtures.ARTIFACT_DIGEST,
                VariantRulesFixtures.SPACE_VERSION,
                Map.of(key, ParameterValue.of(false)));

        assertThat(preview.overrides()).containsExactly(Map.entry(key, ParameterValue.of(false)));
        assertThat(preview.rules().value(key)).isEqualTo(ParameterValue.of(false));
        assertThat(rules.preview(VariantRulesFixtures.ARTIFACT_DIGEST, VariantRulesFixtures.SPACE_VERSION, Map.of())
                        .rules()
                        .value(key))
                .isEqualTo(ParameterValue.of(true));
    }

    @Test
    void aBaselineWithoutTheNormalVictoryKeyIsNamedByTheBaselineCheck() {
        var document = (tools.jackson.databind.node.ObjectNode)
                new tools.jackson.databind.json.JsonMapper().readTree(VariantRulesFixtures.baselineText());
        ((tools.jackson.databind.node.ObjectNode) document.get("properties"))
                .remove("game.rules.victory.normal-victory");
        var old = new BaselineRulesCatalog.Baseline(document.toString(), EffectiveRules.parse(document));
        var oldRules = new VariantRules(VariantRulesFixtures.spaces(), VariantRulesFixtures.catalogOf(old));

        assertThat(oldRules.baselineGaps(VariantRulesFixtures.SPACE_VERSION))
                .singleElement()
                .satisfies(
                        gap -> assertThat(gap.missing()).containsExactly("boolean game.rules.victory.normal-victory"));
    }

    @Test
    void theRetiredRewriteWindowIsRefusedOnTheNewestSpaceNamingItsKey() {
        var overrides = Map.of("game.rules.rewrite-latest-round", ParameterValue.of(new BigDecimal("2")));

        assertThatThrownBy(() -> rules.preview(
                        VariantRulesFixtures.ARTIFACT_DIGEST, VariantRulesFixtures.SPACE_VERSION, overrides))
                .isInstanceOfSatisfying(ExperimentValidationException.class, e -> {
                    assertThat(e.reason()).contains(VariantRulesReason.UNKNOWN_PARAMETER);
                    assertThat(e.field()).contains("overrides.game.rules.rewrite-latest-round");
                    assertThat(e.getMessage()).contains("game.rules.rewrite-latest-round");
                });
    }

    @Test
    void anOverrideOfTheRetiredTapestryBooleanIsRefusedNamingItsReplacement() {
        var overrides = Map.of("game.rules.tapestry-absorbs-chain-conflict", ParameterValue.of(true));

        assertThatThrownBy(() -> rules.preview(
                        VariantRulesFixtures.ARTIFACT_DIGEST, VariantRulesFixtures.SPACE_VERSION, overrides))
                .isInstanceOfSatisfying(ExperimentValidationException.class, e -> {
                    assertThat(e.reason()).contains(VariantRulesReason.UNKNOWN_PARAMETER);
                    assertThat(e.field()).contains("overrides.game.rules.tapestry-absorbs-chain-conflict");
                    assertThat(e.getMessage()).contains("game.rules.tapestry.protection");
                });
    }

    @Test
    void aBaselineThatStillCarriesTheTapestryBooleanIsRefusedNamingItsReplacement() {
        var retired = VariantRulesFixtures.baseline()
                .with(new TreeMap<>(Map.of(
                        "game.rules.tapestry-absorbs-chain-conflict", JsonNodeFactory.instance.booleanNode(true))));
        var catalog = VariantRulesFixtures.catalogOf(
                new BaselineRulesCatalog.Baseline(retired.document().toString(), retired));
        var withRetired = new VariantRules(VariantRulesFixtures.spaces(), catalog);
        var overrides = Map.of("game.rules.win-score-threshold", ParameterValue.of(new BigDecimal("22")));

        assertThatThrownBy(() -> withRetired.preview(
                        VariantRulesFixtures.ARTIFACT_DIGEST, VariantRulesFixtures.SPACE_VERSION, overrides))
                .isInstanceOfSatisfying(ExperimentValidationException.class, e -> {
                    assertThat(e.reason()).contains(VariantRulesReason.UNKNOWN_BASELINE);
                    assertThat(e.getMessage())
                            .contains("game.rules.tapestry-absorbs-chain-conflict")
                            .contains("game.rules.tapestry.protection");
                });
        assertThat(withRetired.baselineGaps(VariantRulesFixtures.SPACE_VERSION))
                .singleElement()
                .satisfies(gap -> assertThat(gap.missing())
                        .contains("retired game.rules.tapestry-absorbs-chain-conflict (set "
                                + "game.rules.tapestry.protection instead)"));
    }

    private static EffectiveRules retiredBaseline() {
        return VariantRulesFixtures.baseline()
                .with(new TreeMap<>(Map.of(
                        "game.rules.tapestry-absorbs-chain-conflict", JsonNodeFactory.instance.booleanNode(true))));
    }

    private static VariantRules withRetiredBaseline() {
        var retired = retiredBaseline();
        return new VariantRules(
                VariantRulesFixtures.spaces(),
                VariantRulesFixtures.catalogOf(
                        new BaselineRulesCatalog.Baseline(retired.document().toString(), retired)));
    }

    @Test
    void aPreviewWithoutOverridesStillRefusesABaselineCarryingTheTapestryBoolean() {
        var withRetired = withRetiredBaseline();
        Map<String, ParameterValue> none = Map.of();

        assertThatThrownBy(() -> withRetired.preview(
                        VariantRulesFixtures.ARTIFACT_DIGEST, VariantRulesFixtures.SPACE_VERSION, none))
                .isInstanceOfSatisfying(ExperimentValidationException.class, e -> {
                    assertThat(e.reason()).contains(VariantRulesReason.UNKNOWN_BASELINE);
                    assertThat(e.getMessage()).contains("game.rules.tapestry.protection");
                });
    }

    @Test
    void aVariantThatNamesTheSpaceWithoutOverridesIsCheckedAgainstIt() {
        var withRetired = withRetiredBaseline();
        var variant = VariantRulesFixtures.variant("baseline", "c".repeat(64), "{}");
        variant.put("parameterSpaceVersion", VariantRulesFixtures.SPACE_VERSION);
        var manifest = VariantRulesFixtures.manifest(variant);

        assertThatThrownBy(() -> withRetired.freeze(manifest))
                .isInstanceOfSatisfying(ExperimentValidationException.class, e -> {
                    assertThat(e.reason()).contains(VariantRulesReason.UNKNOWN_BASELINE);
                    assertThat(e.field()).contains("variants[0].rulesArtifact.digest");
                });
    }

    @Test
    void aVariantWithoutASpaceOrOverridesKeepsItsBaselineEvenWithTheTapestryBoolean() {
        var withRetired = withRetiredBaseline();
        var digest = retiredBaseline().digest();
        var manifest = VariantRulesFixtures.manifest(VariantRulesFixtures.variant("baseline", digest, "{}"));

        var frozen = withRetired.freeze(manifest);

        assertThat(variantAt(frozen, 0).path("effectiveRulesDigest").asString()).isEqualTo(digest);
        assertThat(variantAt(frozen, 0).has("parameterSpaceVersion")).isFalse();
    }

    @Test
    void aThreadShiftBelowZeroIsRefusedOnTheNewestSpace() {
        var overrides = Map.of("game.rules.probability.thread-shift", ParameterValue.of(new BigDecimal("-1")));

        assertThatThrownBy(() -> rules.preview(
                        VariantRulesFixtures.ARTIFACT_DIGEST, VariantRulesFixtures.SPACE_VERSION, overrides))
                .isInstanceOfSatisfying(ExperimentValidationException.class, e -> {
                    assertThat(e.reason()).contains(VariantRulesReason.OUT_OF_RANGE);
                    assertThat(e.field()).contains("overrides.game.rules.probability.thread-shift");
                });
    }
}
