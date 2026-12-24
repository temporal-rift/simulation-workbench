package io.github.temporalrift.workbench.experiment.infrastructure.adapter.in.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import io.github.temporalrift.workbench.WorkbenchIntegrationTest;
import io.github.temporalrift.workbench.experiment.EffectiveRules;
import io.github.temporalrift.workbench.experiment.VariantRulesFixtures;

/** A designer states a variant as a baseline plus overrides, previews its rules, freezes it and reads them back. */
@WorkbenchIntegrationTest
class VariantRulesIT {

    private static final String THRESHOLD = "game.rules.win-score-threshold";
    private static final String PUSH_II = "game.rules.probability.push-shift.II";
    private static final String SUPPRESS_II = "game.rules.probability.suppress-shift.II";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private JsonNode preview(String overridesJson) throws Exception {
        var request = "{\"rulesArtifact\": {\"digest\": \"" + VariantRulesFixtures.ARTIFACT_DIGEST
                + "\"}, \"parameterSpaceVersion\": 5, \"overrides\": " + overridesJson + "}";
        var response = mockMvc.perform(post("/api/v1/variant-rules-previews")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:read")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return objectMapper.readTree(response);
    }

    private String create(String overridesJson) throws Exception {
        var digest = preview(overridesJson).get("effectiveRulesDigest").asString();
        var manifest = VariantRulesFixtures.manifest(
                VariantRulesFixtures.variant(
                        "baseline", VariantRulesFixtures.baseline().digest(), "{}"),
                VariantRulesFixtures.variant("candidate", digest, overridesJson));
        var response = mockMvc.perform(post("/api/v1/experiments")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:write")))
                        .header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(manifest)))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return objectMapper.readTree(response).get("experimentId").asString();
    }

    private JsonNode rulesOf(String experimentId, String label) throws Exception {
        var response = mockMvc.perform(get("/api/v1/experiments/{id}/variants/{label}/rules", experimentId, label)
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:read"))))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return objectMapper.readTree(response);
    }

    @Test
    void theParameterSpaceIsServedWithItsParametersConstraintsAndHeldFixedList() throws Exception {
        mockMvc.perform(get("/api/v1/parameter-spaces/5")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:read"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(5))
                .andExpect(jsonPath("$.parameters.length()").value(84))
                .andExpect(jsonPath("$.parameters[0].type").value("NUMBER"))
                .andExpect(jsonPath("$.parameters[0].key").value(THRESHOLD))
                .andExpect(jsonPath("$.parameters[0].baseline").value(20))
                .andExpect(jsonPath("$.parameters[0].min").value(16))
                .andExpect(jsonPath("$.parameters[0].max").value(26))
                .andExpect(jsonPath("$.parameters[0].step").value(1))
                .andExpect(jsonPath("$.derived[*].key")
                        .value(contains(
                                "game.rules.probability.suppress-shift.I",
                                "game.rules.probability.suppress-shift.II",
                                "game.rules.probability.suppress-shift.III")))
                .andExpect(jsonPath("$.constraints.length()").value(12))
                .andExpect(jsonPath("$.constraints[8].id").value("C-11"))
                .andExpect(jsonPath("$.heldFixed[0].key").value("game.rules.max-eras"));
    }

    @Test
    void everyServedParameterSpaceIsListedInVersionOrder() throws Exception {
        mockMvc.perform(get("/api/v1/parameter-spaces")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:read"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].version").value(5));
    }

    @Test
    void anUnservedParameterSpaceIsNotFound() throws Exception {
        mockMvc.perform(get("/api/v1/parameter-spaces/1")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:read"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
    }

    @Test
    void choiceAndListParametersAndTheRetiredKeyAreServed() throws Exception {
        var protection = "game.rules.tapestry.protection";
        var awards = "game.rules.standings.awards";
        var eraserCredit = "game.rules.scoring.exclusive-credit-groups.eraser-credit";

        mockMvc.perform(get("/api/v1/parameter-spaces/5")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:read"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.parameters[?(@.key=='" + protection + "')].type")
                        .value("CHOICE"))
                .andExpect(jsonPath("$.parameters[?(@.key=='" + protection + "')].baseline")
                        .value("CONFLICT_STANDS"))
                .andExpect(jsonPath("$.parameters[?(@.key=='" + protection + "')].values[2]")
                        .value("BLOCKS_ERASURE"))
                .andExpect(jsonPath("$.parameters[?(@.key=='" + awards + "')].type")
                        .value("LIST"))
                .andExpect(jsonPath("$.parameters[?(@.key=='" + awards + "')].baseline[0]")
                        .value(2))
                .andExpect(jsonPath("$.parameters[?(@.key=='" + awards + "')].rule.kind")
                        .value("NON_INCREASING_INTEGERS"))
                .andExpect(jsonPath("$.parameters[?(@.key=='" + awards + "')].rule.firstMax")
                        .value(4))
                .andExpect(jsonPath("$.parameters[?(@.key=='" + eraserCredit + "')].baseline")
                        .value(contains(nullValue())))
                .andExpect(jsonPath("$.parameters[?(@.key=='" + eraserCredit + "')].optional")
                        .value(true))
                .andExpect(jsonPath("$.parameters[?(@.key=='" + eraserCredit + "')].rule.kind")
                        .value("ALLOWED_LISTS"))
                .andExpect(jsonPath("$.parameters[?(@.key=='" + eraserCredit + "')].rule.lists[0][2]")
                        .value("ANNIHILATION_WASTED"))
                .andExpect(jsonPath("$.retired[0].key").value("game.rules.tapestry-absorbs-chain-conflict"))
                .andExpect(jsonPath("$.retired[0].replacement").value(protection));
    }

    @Test
    void aPreviewAppliesAChoiceAListAndAnAbsentGroup() throws Exception {
        var protection = "game.rules.tapestry.protection";
        var awards = "game.rules.standings.awards";
        var eraserCredit = "game.rules.scoring.exclusive-credit-groups.eraser-credit";

        var preview = preview("{\"" + protection + "\": \"BLOCKS_ERASURE\", \"" + awards + "\": [3, 1, 0], \""
                + eraserCredit + "\": null}");

        assertThat(preview.at("/rules/properties").get(protection).asString()).isEqualTo("BLOCKS_ERASURE");
        assertThat(preview.at("/rules/properties").get(awards)).hasToString("[3,1,0]");
        assertThat(preview.at("/rules/properties").has(eraserCredit)).isFalse();
        assertThat(preview.get("overrides").propertyNames()).containsExactly(awards, protection);
    }

    @Test
    void anUnknownModeIsRefusedOutOfRange() throws Exception {
        previewSpaceTwo("{\"game.rules.tapestry.protection\": \"SHIELDS\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("OUT_OF_RANGE"))
                .andExpect(jsonPath("$.field").value("overrides.game.rules.tapestry.protection"));
    }

    @Test
    void aPreviewReturnsTheRulesTheirDigestAndTheNormalisedOverrides() throws Exception {
        var preview = preview("{\"" + PUSH_II + "\": 25, \"" + THRESHOLD + "\": 20}");

        var rules = EffectiveRules.parse(preview.get("rules"));
        assertThat(rules.number(PUSH_II))
                .hasValueSatisfying(value -> assertThat(value).isEqualByComparingTo("25"));
        assertThat(rules.number(SUPPRESS_II))
                .hasValueSatisfying(value -> assertThat(value).isEqualByComparingTo("-25"));
        assertThat(preview.get("effectiveRulesDigest").asString()).isEqualTo(rules.digest());
        assertThat(preview.get("overrides").propertyNames()).containsExactly(PUSH_II);
    }

    @Test
    void aPreviewOfTheBaselineValueIsTheBaseline() throws Exception {
        var preview = preview("{\"" + THRESHOLD + "\": 20}");

        assertThat(preview.get("effectiveRulesDigest").asString())
                .isEqualTo(VariantRulesFixtures.baseline().digest());
        assertThat(preview.get("overrides").isEmpty()).isTrue();
    }

    @Test
    void aRefusedPreviewNamesTheReasonAndTheOffendingValue() throws Exception {
        mockMvc.perform(post("/api/v1/variant-rules-previews")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:read")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rulesArtifact\": {\"digest\": \"" + VariantRulesFixtures.ARTIFACT_DIGEST
                                + "\"}, \"parameterSpaceVersion\": 5, \"overrides\": {\"" + THRESHOLD + "\": 27}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.reason").value("OUT_OF_RANGE"))
                .andExpect(jsonPath("$.field").value("overrides." + THRESHOLD));
    }

    @Test
    void anOverrideOfTheRetiredTapestryBooleanIsRefusedNamingTheProtectionMode() throws Exception {
        mockMvc.perform(post("/api/v1/variant-rules-previews")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:read")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rulesArtifact\": {\"digest\": \"" + VariantRulesFixtures.ARTIFACT_DIGEST
                                + "\"}, \"parameterSpaceVersion\": 5,"
                                + " \"overrides\": {\"game.rules.tapestry-absorbs-chain-conflict\": true}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("UNKNOWN_PARAMETER"))
                .andExpect(jsonPath("$.field").value("overrides.game.rules.tapestry-absorbs-chain-conflict"))
                .andExpect(jsonPath("$.detail").value(containsString("game.rules.tapestry.protection")));
    }

    @Test
    void aViolatedConstraintIsNamedByItsId() throws Exception {
        mockMvc.perform(post("/api/v1/variant-rules-previews")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:read")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rulesArtifact\": {\"digest\": \"" + VariantRulesFixtures.ARTIFACT_DIGEST
                                + "\"}, \"parameterSpaceVersion\": 5,"
                                + " \"overrides\": {\"game.rules.card-category-weights.PARADOX\": 20}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("CONSTRAINT_VIOLATED"))
                .andExpect(jsonPath("$.constraintId").value("C-11"));
    }

    @Test
    void aFrozenVariantServesTheRulesItsDigestNames() throws Exception {
        var experimentId = create("{\"" + PUSH_II + "\": 25, \"" + THRESHOLD + "\": 22}");

        for (var label : new String[] {"baseline", "candidate"}) {
            var rules = EffectiveRules.parse(rulesOf(experimentId, label));
            var frozen = objectMapper.readTree(jdbcTemplate.queryForObject(
                    "select manifest_json from experiment where experiment_id = ?",
                    String.class,
                    UUID.fromString(experimentId)));
            var variant = frozen.get("variants")
                    .valueStream()
                    .filter(candidate -> label.equals(candidate.get("label").asString()))
                    .findFirst()
                    .orElseThrow();
            assertThat(rules.digest())
                    .as(label)
                    .isEqualTo(variant.get("effectiveRulesDigest").asString());
        }
        assertThat(EffectiveRules.parse(rulesOf(experimentId, "candidate")).number(THRESHOLD))
                .hasValueSatisfying(value -> assertThat(value).isEqualByComparingTo("22"));
    }

    @Test
    void variantsListingTheSameOverridesInAnotherOrderFreezeTheSameRules() throws Exception {
        var forward = create("{\"" + PUSH_II + "\": 25, \"" + THRESHOLD + "\": 22}");
        var reverse = create("{\"" + THRESHOLD + "\": 22, \"" + PUSH_II + "\": 25}");

        assertThat(rulesOf(reverse, "candidate")).isEqualTo(rulesOf(forward, "candidate"));
        assertThat(frozenVariant(reverse, "candidate")).isEqualTo(frozenVariant(forward, "candidate"));
    }

    private JsonNode frozenVariant(String experimentId, String label) throws Exception {
        var response = mockMvc.perform(get("/api/v1/experiments/{id}", experimentId)
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:read"))))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return objectMapper
                .readTree(response)
                .get("manifest")
                .get("variants")
                .valueStream()
                .filter(candidate -> label.equals(candidate.get("label").asString()))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void theFrozenBaselineDocumentIsRetainedWithTheExperiment() throws Exception {
        var experimentId = create("{\"" + PUSH_II + "\": 25}");

        var retained = jdbcTemplate.queryForObject(
                "select document from experiment_baseline where experiment_id = ? and rules_artifact_digest = ?",
                String.class,
                UUID.fromString(experimentId),
                VariantRulesFixtures.ARTIFACT_DIGEST);
        assertThat(retained).isEqualTo(VariantRulesFixtures.baselineText());
    }

    @Test
    void aFrozenVariantWithoutRetainedRulesOrAnUnknownLabelIsNotFound() throws Exception {
        var experimentId = create("{\"" + PUSH_II + "\": 25}");

        mockMvc.perform(get("/api/v1/experiments/{id}/variants/{label}/rules", experimentId, "missing")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:read"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mockMvc.perform(get("/api/v1/experiments/{id}/variants/{label}/rules", UUID.randomUUID(), "baseline")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:read"))))
                .andExpect(status().isNotFound());
    }

    @Test
    void aBooleanOverrideOfANumericParameterIsRefusedAsTheWrongType() throws Exception {
        mockMvc.perform(post("/api/v1/variant-rules-previews")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:read")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rulesArtifact\": {\"digest\": \"" + VariantRulesFixtures.ARTIFACT_DIGEST
                                + "\"}, \"parameterSpaceVersion\": 5, \"overrides\": {\"" + THRESHOLD + "\": true}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.reason").value("WRONG_TYPE"))
                .andExpect(jsonPath("$.field").value("overrides." + THRESHOLD));

        var manifest = VariantRulesFixtures.manifest(
                VariantRulesFixtures.variant(
                        "baseline", VariantRulesFixtures.baseline().digest(), "{}"),
                VariantRulesFixtures.variant("candidate", "f".repeat(64), "{\"" + THRESHOLD + "\": true}"));

        mockMvc.perform(post("/api/v1/experiments")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:write")))
                        .header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(manifest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_EXPERIMENT"))
                .andExpect(jsonPath("$.reason").value("WRONG_TYPE"))
                .andExpect(jsonPath("$.field").value("variants[1].overrides." + THRESHOLD));
    }

    private static final String SHIELD = "game.rules.scoring.written-outcome-shields-annihilation";
    private static final String ERASED_WEIGHT = "game.rules.probability.erased-weight-to-written-outcome";
    private static final String EARLIEST_ROUND = "game.rules.annihilate-earliest-round";

    private org.springframework.test.web.servlet.ResultActions previewSpaceTwo(String overridesJson) throws Exception {
        return mockMvc.perform(post("/api/v1/variant-rules-previews")
                .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:read")))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"rulesArtifact\": {\"digest\": \"" + VariantRulesFixtures.ARTIFACT_DIGEST
                        + "\"}, \"parameterSpaceVersion\": 5, \"overrides\": " + overridesJson + "}"));
    }

    @Test
    void parameterSpaceTwoServesTheBetWindowInPlaceOfTheRewriteWindowAndAThreadShiftFromZero() throws Exception {
        mockMvc.perform(get("/api/v1/parameter-spaces/5")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:read"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(5))
                .andExpect(jsonPath("$.parameters[?(@.key=='game.rules.faction-bet-latest-round')].baseline")
                        .value(2))
                .andExpect(jsonPath("$.parameters[?(@.key=='game.rules.rewrite-latest-round')]")
                        .isEmpty())
                .andExpect(jsonPath("$.parameters[?(@.key=='game.rules.probability.thread-shift')].min")
                        .value(0))
                .andExpect(jsonPath("$.parameters[?(@.key=='game.rules.probability.thread-shift')].baseline")
                        .value(0))
                .andExpect(jsonPath("$.parameters.length()").value(84))
                .andExpect(jsonPath("$.parameters[?(@.key=='" + EARLIEST_ROUND + "')].type")
                        .value("NUMBER"))
                .andExpect(jsonPath("$.parameters[?(@.key=='" + EARLIEST_ROUND + "')].baseline")
                        .value(2))
                .andExpect(jsonPath("$.parameters[?(@.key=='" + EARLIEST_ROUND + "')].max")
                        .value(3))
                .andExpect(jsonPath("$.parameters[?(@.key=='" + SHIELD + "')].type")
                        .value("BOOLEAN"))
                .andExpect(jsonPath("$.parameters[?(@.key=='" + SHIELD + "')].baseline")
                        .value(true))
                .andExpect(
                        jsonPath("$.parameters[?(@.key=='" + SHIELD + "')].min").isEmpty())
                .andExpect(jsonPath("$.parameters[?(@.key=='" + ERASED_WEIGHT + "')].services[0]")
                        .value("timeline-service"));
    }

    @Test
    void aBooleanOverrideOfASpaceTwoParameterAppliesAndOneEqualToTheBaselineIsDropped() throws Exception {
        previewSpaceTwo("{\"" + SHIELD + "\": false, \"" + EARLIEST_ROUND + "\": 1, \"" + ERASED_WEIGHT + "\": true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rules.properties['" + SHIELD + "']").value(false))
                .andExpect(
                        jsonPath("$.rules.properties['" + EARLIEST_ROUND + "']").value(1))
                .andExpect(jsonPath("$.overrides['" + SHIELD + "']").value(false))
                .andExpect(jsonPath("$.overrides['" + ERASED_WEIGHT + "']").doesNotExist());
    }

    @Test
    void theRecordingVariantTurnsNormalVictoryOffAndItsEffectiveRulesCarryFalse() throws Exception {
        var normalVictory = "game.rules.victory.normal-victory";

        mockMvc.perform(get("/api/v1/parameter-spaces/5")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:read"))))
                .andExpect(jsonPath("$.parameters[?(@.key=='" + normalVictory + "')].type")
                        .value("BOOLEAN"))
                .andExpect(jsonPath("$.parameters[?(@.key=='" + normalVictory + "')].baseline")
                        .value(true));
        previewSpaceTwo("{\"" + normalVictory + "\": false}")
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$.rules.properties['" + normalVictory + "']").value(false))
                .andExpect(jsonPath("$.overrides['" + normalVictory + "']").value(false));
    }

    @Test
    void aNumberForABooleanParameterIsRefusedAsTheWrongType() throws Exception {
        previewSpaceTwo("{\"" + SHIELD + "\": 1}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.reason").value("WRONG_TYPE"))
                .andExpect(jsonPath("$.field").value("overrides." + SHIELD));
    }

    @Test
    void anEarliestRoundAboveTheRangeIsRefusedAsOutOfRange() throws Exception {
        previewSpaceTwo("{\"" + EARLIEST_ROUND + "\": 4}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("OUT_OF_RANGE"));
    }

    @Test
    void creatingWithARefusedOverrideNamesTheValueAtItsPlaceInTheManifest() throws Exception {
        var manifest = VariantRulesFixtures.manifest(
                VariantRulesFixtures.variant(
                        "baseline", VariantRulesFixtures.baseline().digest(), "{}"),
                VariantRulesFixtures.variant("candidate", "f".repeat(64), "{\"" + THRESHOLD + "\": 27}"));

        mockMvc.perform(post("/api/v1/experiments")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_simulation:write")))
                        .header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(manifest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_EXPERIMENT"))
                .andExpect(jsonPath("$.reason").value("OUT_OF_RANGE"))
                .andExpect(jsonPath("$.field").value("variants[1].overrides." + THRESHOLD));
    }
}
