package io.github.temporalrift.workbench.experiment.domain.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import io.github.temporalrift.workbench.experiment.BaselineRulesCatalog;
import io.github.temporalrift.workbench.experiment.EffectiveRules;
import io.github.temporalrift.workbench.experiment.VariantRulesFixtures;
import io.github.temporalrift.workbench.shared.rules.ParameterValue;

/** The published scoring candidate: its rules document and the arms an experiment plays on it. */
class ScoringCandidateDocumentTest {

    private static final Path FOLDER = Path.of("examples/scoring-candidate/1.0.0");
    private static final Path PLAY_STYLES = Path.of("examples/play-styles/1.2.0");
    private static final String DELTAS = "game.rules.scoring.score-deltas.";
    private static final JsonMapper JSON = new JsonMapper();

    private static String text(Path path) throws IOException {
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    private static EffectiveRules rules(Path folder) throws IOException {
        return EffectiveRules.parse(JSON.readTree(text(folder.resolve("effective-rules.json"))));
    }

    @Test
    void theCandidateCarriesThePlayStyleRulesWithTheScreenedScoring() throws IOException {
        var candidate = rules(FOLDER);

        assertThat(candidate.value("game.rules.standings.format"))
                .isEqualTo(new ParameterValue.Choice("ERA_PLACEMENT"));
        assertThat(candidate.properties().get("game.rules.standings.awards")).isEqualTo(JSON.readTree("[2,1]"));
        assertThat(candidate.properties().get("game.rules.scoring.exclusive-credit-groups.eraser-credit"))
                .isEqualTo(
                        JSON.readTree("[\"ANNIHILATED_OUTCOME\",\"CORRUPTED_OPPONENT_CARD\",\"ANNIHILATION_WASTED\"]"));
        assertThat(candidate.flag("game.rules.scoring.mimic-requires-copied-transfer"))
                .contains(true);
        assertThat(candidate.flag("game.rules.victory.normal-victory")).contains(false);
        assertThat(candidate.number("game.rules.victory.weaver-chain-length"))
                .map(Number::intValue)
                .contains(3);
        assertThat(candidate.value("game.rules.tapestry.protection"))
                .isEqualTo(new ParameterValue.Choice("CONFLICT_STANDS"));
        assertThat(candidate.flag("game.rules.paradox.chain-conflict")).contains(true);
        for (var reason : new String[] {
            "DECLARED_OUTCOME_VOIDED", "SECRET_OUTCOME_VOIDED", "WRITTEN_OUTCOME_VOIDED", "CHAIN_LINK_VOIDED"
        }) {
            assertThat(candidate.number(DELTAS + reason))
                    .as(reason)
                    .map(Number::intValue)
                    .contains(1);
        }
        var sheet = new TreeMap<String, Integer>();
        sheet.put("DECLARED_OUTCOME_WON", 3);
        sheet.put("DECLARED_OUTCOME_WON_WITH_RALLY", 5);
        sheet.put("EXPOSE_SIGNATURE_REVEALED", 0);
        sheet.put("ANNIHILATED_OUTCOME", 3);
        sheet.put("CORRUPTED_OPPONENT_CARD", 2);
        sheet.put("ANNIHILATION_WASTED", 0);
        sheet.put("EVENT_RESOLVED_AS_WRITTEN", 4);
        sheet.put("FULFILLMENT_SUCCEEDED", 5);
        sheet.put("SECRET_OUTCOME_WON", 3);
        sheet.put("MIMIC_CONTRIBUTED_TO_WIN", 2);
        sheet.put("MIMIC_NEVER_TRACED", 0);
        sheet.put("CHAIN_LINK_ADDED", 4);
        sheet.put("CHAIN_COMPLETED", 1);
        sheet.forEach((reason, points) -> assertThat(candidate.number(DELTAS + reason))
                .as(reason)
                .map(Number::intValue)
                .contains(points));
    }

    @Test
    void bothDocumentsCarryParameterSpaceFive() throws IOException {
        var space = VariantRulesFixtures.spaces().all().getFirst();

        assertThat(VariantMaterializer.missing(rules(FOLDER), space)).isEmpty();
        assertThat(VariantMaterializer.retiredCarried(rules(FOLDER), space)).isEmpty();
        assertThat(VariantMaterializer.missing(rules(PLAY_STYLES), space)).isEmpty();
    }

    @Test
    void theReissuedPlayStyleRulesServeTheNewSettingsAtTheirServedValues() throws IOException {
        var playStyles = rules(PLAY_STYLES);
        var space = VariantRulesFixtures.spaces().all().getFirst();

        for (var key : new String[] {
            "game.rules.standings.format",
            "game.rules.standings.awards",
            "game.rules.scoring.exclusive-credit-groups.eraser-credit",
            "game.rules.scoring.mimic-requires-copied-transfer",
            DELTAS + "DECLARED_OUTCOME_VOIDED",
            DELTAS + "CHAIN_LINK_VOIDED",
            "game.rules.tapestry.protection"
        }) {
            assertThat(playStyles.value(key))
                    .as(key)
                    .isEqualTo(space.parameter(key).orElseThrow().baselineValue());
        }
    }

    @Test
    void anExperimentWithEveryArmIsAcceptedWithEachArmsDigest() throws IOException {
        var document = text(FOLDER.resolve("effective-rules.json"));
        var candidate = rules(FOLDER);
        var rules = new VariantRules(
                VariantRulesFixtures.spaces(),
                VariantRulesFixtures.catalogOf(new BaselineRulesCatalog.Baseline(document, candidate)));
        var arms = JSON.readTree(text(FOLDER.resolve("arms.json")));
        var version = arms.get("parameterSpaceVersion").asInt();
        var variants = new ArrayList<ObjectNode>();
        var digests = new ArrayList<String>();
        for (var arm : arms.get("arms")) {
            var overrides = VariantRules.overridesOf(arm);
            var digest = rules.preview(VariantRulesFixtures.ARTIFACT_DIGEST, version, overrides)
                    .digest();
            digests.add(digest);
            variants.add(VariantRulesFixtures.variant(
                    arm.get("name").asString(), digest, arm.get("overrides").toString()));
        }

        var frozen = rules.freeze(VariantRulesFixtures.manifest(variants.toArray(ObjectNode[]::new)));

        var frozenVariants = frozen.manifest().get("variants");
        assertThat(frozenVariants).hasSize(4);
        for (var index = 0; index < frozenVariants.size(); index++) {
            JsonNode variant = frozenVariants.get(index);
            assertThat(variant.get("effectiveRulesDigest").asString()).isEqualTo(digests.get(index));
            assertThat(rules.frozenRules(candidate, variant).digest()).isEqualTo(digests.get(index));
        }
        assertThat(digests).doesNotHaveDuplicates().first().isEqualTo(candidate.digest());
        assertThat(rules.frozenRules(candidate, frozenVariants.get(1)).value("game.rules.tapestry.protection"))
                .isEqualTo(new ParameterValue.Choice("BLOCKS_ERASURE"));
    }
}
