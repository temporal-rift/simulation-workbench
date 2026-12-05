package io.github.temporalrift.workbench.experiment.domain.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import io.github.temporalrift.workbench.experiment.EffectiveRules;
import io.github.temporalrift.workbench.experiment.VariantRulesFixtures;
import io.github.temporalrift.workbench.experiment.domain.VariantRulesReason;
import io.github.temporalrift.workbench.shared.rules.ParameterValue;

/** The choice and list parameters of parameter space 5, which carry the scoring candidate's settings. */
class CandidateParametersTest {

    private static final String FORMAT = "game.rules.standings.format";
    private static final String AWARDS = "game.rules.standings.awards";
    private static final String ERASER_CREDIT = "game.rules.scoring.exclusive-credit-groups.eraser-credit";
    private static final String MIMIC = "game.rules.scoring.mimic-requires-copied-transfer";
    private static final String PROTECTION = "game.rules.tapestry.protection";
    private static final String CHAIN_CONFLICT = "game.rules.paradox.chain-conflict";
    private static final String DELTAS = "game.rules.scoring.score-deltas.";
    private static final String LADDER =
            "[\"ANNIHILATED_OUTCOME\",\"CORRUPTED_OPPONENT_CARD\",\"ANNIHILATION_WASTED\"]";
    private static final List<String> SERVICE = List.of("game-service");

    private static final JsonMapper JSON = new JsonMapper();

    private final EffectiveRules baseline = VariantRulesFixtures.baseline();
    private final ParameterSpace space = VariantRulesFixtures.spaces().all().getFirst();

    private static ParameterValue value(String json) {
        return ParameterValue.of(JSON.readTree(json));
    }

    private VariantMaterializer.Materialized materialize(String key, String json) {
        return VariantMaterializer.materialize(baseline, space, Map.of(key, value(json)));
    }

    private VariantRulesRefusal refusal(String key, String json) {
        return catchThrowableOfType(VariantRulesRefusal.class, () -> materialize(key, json));
    }

    private static BigDecimal n(String value) {
        return new BigDecimal(value);
    }

    @Test
    void revisionFiveDeclaresTheCandidateSettingsWithTheServedBaselines() {
        assertThat(space.version()).isEqualTo(5);
        assertThat(space.parameter(FORMAT))
                .contains(new ParameterSpace.ChoiceParameter(
                        FORMAT, SERVICE, "TOTAL", List.of("TOTAL", "ERA_PLACEMENT")));
        assertThat(space.parameter(AWARDS))
                .contains(new ParameterSpace.ListParameter(
                        AWARDS,
                        SERVICE,
                        value("[2,1]"),
                        false,
                        new ParameterSpace.NonIncreasingIntegers(1, 4, 1, 4, 0)));
        assertThat(space.parameter(ERASER_CREDIT))
                .contains(new ParameterSpace.ListParameter(
                        ERASER_CREDIT,
                        SERVICE,
                        ParameterValue.Absent.INSTANCE,
                        true,
                        new ParameterSpace.AllowedLists(List.of((ParameterValue.Items) value(LADDER)))));
        assertThat(space.parameter(MIMIC)).contains(new ParameterSpace.BooleanParameter(MIMIC, SERVICE, false));
        for (var reason : List.of(
                "DECLARED_OUTCOME_VOIDED", "SECRET_OUTCOME_VOIDED", "WRITTEN_OUTCOME_VOIDED", "CHAIN_LINK_VOIDED")) {
            assertThat(space.parameter(DELTAS + reason))
                    .contains(new ParameterSpace.NumberParameter(
                            DELTAS + reason, SERVICE, n("0"), n("0"), n("3"), n("1")));
        }
        assertThat(space.parameter(PROTECTION))
                .contains(new ParameterSpace.ChoiceParameter(
                        PROTECTION,
                        List.of("timeline-service"),
                        "CONFLICT_STANDS",
                        List.of("CONFLICT_STANDS", "ABSORBS", "BLOCKS_ERASURE")));
        assertThat(space.parameter(CHAIN_CONFLICT))
                .contains(new ParameterSpace.BooleanParameter(CHAIN_CONFLICT, List.of("timeline-service"), true));
    }

    @Test
    void theLadderAndMimicRangesWiden() {
        assertThat(space.parameter(DELTAS + "ANNIHILATED_OUTCOME"))
                .contains(new ParameterSpace.NumberParameter(
                        DELTAS + "ANNIHILATED_OUTCOME", SERVICE, n("3"), n("2"), n("5"), n("1")));
        assertThat(space.parameter(DELTAS + "CORRUPTED_OPPONENT_CARD"))
                .contains(new ParameterSpace.NumberParameter(
                        DELTAS + "CORRUPTED_OPPONENT_CARD", SERVICE, n("2"), n("0"), n("3"), n("1")));
        assertThat(space.parameter(DELTAS + "ANNIHILATION_WASTED"))
                .contains(new ParameterSpace.NumberParameter(
                        DELTAS + "ANNIHILATION_WASTED", SERVICE, n("0"), n("-2"), n("0"), n("1")));
        assertThat(space.parameter(DELTAS + "MIMIC_CONTRIBUTED_TO_WIN"))
                .contains(new ParameterSpace.NumberParameter(
                        DELTAS + "MIMIC_CONTRIBUTED_TO_WIN", SERVICE, n("1"), n("0"), n("4"), n("1")));
    }

    @Test
    void nonIncreasingAwardsMaterialiseAsTheList() {
        var materialized = materialize(AWARDS, "[3,1,0]");

        assertThat(materialized.rules().value(AWARDS)).isEqualTo(value("[3,1,0]"));
        assertThat(materialized.overrides()).containsExactly(Map.entry(AWARDS, value("[3,1,0]")));
    }

    @Test
    void increasingAwardsAreOutOfRange() {
        var refusal = refusal(AWARDS, "[1,2]");

        assertThat(refusal.reason()).isEqualTo(VariantRulesReason.OUT_OF_RANGE);
        assertThat(refusal.overrideKey()).contains(AWARDS);
    }

    @Test
    void awardsOutsideTheirLengthsAndBoundsAreOutOfRange() {
        for (var awards : List.of("[]", "[5]", "[0]", "[4,3,2,1,0]", "[2,-1]", "[2,1.5]")) {
            assertThat(refusal(AWARDS, awards).reason()).as(awards).isEqualTo(VariantRulesReason.OUT_OF_RANGE);
        }
    }

    @Test
    void awardsOfAnotherTypeAreTheWrongType() {
        assertThat(refusal(AWARDS, "2").reason()).isEqualTo(VariantRulesReason.WRONG_TYPE);
        assertThat(refusal(AWARDS, "null").reason()).isEqualTo(VariantRulesReason.WRONG_TYPE);
    }

    @Test
    void blockingErasureIsAcceptedAndTheRulesCarryIt() {
        var materialized = materialize(PROTECTION, "\"BLOCKS_ERASURE\"");

        assertThat(materialized.rules().value(PROTECTION)).isEqualTo(new ParameterValue.Choice("BLOCKS_ERASURE"));
        assertThat(materialized.digest()).isNotEqualTo(baseline.digest());
    }

    @Test
    void anUnknownModeIsOutOfRange() {
        var refusal = refusal(PROTECTION, "\"SHIELDS\"");

        assertThat(refusal.reason()).isEqualTo(VariantRulesReason.OUT_OF_RANGE);
        assertThat(refusal.overrideKey()).contains(PROTECTION);
        assertThat(refusal).hasMessageContaining("BLOCKS_ERASURE");
    }

    @Test
    void aModeOfAnotherTypeIsTheWrongType() {
        for (var mode : List.of("1", "true", "[\"ABSORBS\"]", "null")) {
            assertThat(refusal(PROTECTION, mode).reason()).as(mode).isEqualTo(VariantRulesReason.WRONG_TYPE);
        }
    }

    @Test
    void theEraserGroupIsAbsentByBaselineAndSetByItsListedValue() {
        assertThat(baseline.properties()).doesNotContainKey(ERASER_CREDIT);

        var materialized = materialize(ERASER_CREDIT, LADDER);

        assertThat(materialized.rules().properties()).containsEntry(ERASER_CREDIT, JSON.readTree(LADDER));
    }

    @Test
    void anAbsentEraserGroupEqualsTheBaseline() {
        var materialized = materialize(ERASER_CREDIT, "null");

        assertThat(materialized.overrides()).isEmpty();
        assertThat(materialized.rules()).isEqualTo(baseline);
    }

    @Test
    void anAbsentOverrideRemovesTheGroupFromABaselineThatSetsIt() {
        var properties = new TreeMap<>(baseline.properties());
        properties.put(ERASER_CREDIT, JSON.readTree(LADDER));
        var withGroup = new EffectiveRules(properties);

        var materialized = VariantMaterializer.materialize(withGroup, space, Map.of(ERASER_CREDIT, value("null")));

        assertThat(materialized.rules().properties()).doesNotContainKey(ERASER_CREDIT);
        assertThat(materialized.rules()).isEqualTo(baseline);
    }

    @Test
    void anUnlistedEraserGroupIsOutOfRangeAndAnotherTypeIsWrong() {
        assertThat(refusal(ERASER_CREDIT, "[\"ANNIHILATED_OUTCOME\",\"CORRUPTED_OPPONENT_CARD\"]")
                        .reason())
                .isEqualTo(VariantRulesReason.OUT_OF_RANGE);
        assertThat(refusal(ERASER_CREDIT, "\"ANNIHILATED_OUTCOME\"").reason()).isEqualTo(VariantRulesReason.WRONG_TYPE);
    }

    @Test
    void aBaselineWithoutTheOptionalGroupCarriesTheSpace() {
        assertThat(VariantMaterializer.missing(baseline, space)).isEmpty();
    }

    @Test
    void aBaselineWithoutTheStandingsFormatLacksIt() {
        var properties = new TreeMap<>(baseline.properties());
        properties.remove(FORMAT);
        properties.remove(AWARDS);

        assertThat(VariantMaterializer.missing(new EffectiveRules(properties), space))
                .containsExactly(Map.entry(AWARDS, "list"), Map.entry(FORMAT, "string"));
    }

    @Test
    void theStoredTextOfEveryKindReadsBack() {
        for (var json :
                List.of("3", "2.5", "true", "\"ERA_PLACEMENT\"", "[2,1]", LADDER, "null", "\"true\"", "\"3\"")) {
            var value = value(json);

            assertThat(ParameterValue.parse(value.text())).as(json).isEqualTo(value);
        }
    }

    @Test
    void numbersInAListCompareByValue() {
        assertThat(value("[2.0,1]")).isEqualTo(value("[2,1]"));
    }
}
