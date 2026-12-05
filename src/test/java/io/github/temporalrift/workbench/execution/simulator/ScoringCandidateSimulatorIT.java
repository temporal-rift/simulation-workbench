package io.github.temporalrift.workbench.execution.simulator;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import io.github.temporalrift.workbench.TestSecurityConfig;
import io.github.temporalrift.workbench.TestcontainersConfiguration;
import io.github.temporalrift.workbench.analysis.application.port.in.GetRunReportUseCase;
import io.github.temporalrift.workbench.analysis.domain.report.Metric;
import io.github.temporalrift.workbench.execution.RunCatalog;
import io.github.temporalrift.workbench.execution.application.port.in.RunBatchUseCase;
import io.github.temporalrift.workbench.execution.application.port.in.StartRunUseCase;
import io.github.temporalrift.workbench.experiment.BaselineRulesCatalog;
import io.github.temporalrift.workbench.experiment.EffectiveRules;
import io.github.temporalrift.workbench.experiment.ExperimentManifests;
import io.github.temporalrift.workbench.experiment.VariantRulesFixtures;
import io.github.temporalrift.workbench.experiment.application.port.in.CreateExperimentUseCase;
import io.github.temporalrift.workbench.experiment.domain.rules.VariantRules;
import io.github.temporalrift.workbench.shared.execution.CaseState;

@SpringBootTest(properties = "workbench.simulator.slots=1")
@ActiveProfiles("test")
@Import({TestcontainersConfiguration.class, TestSecurityConfig.class})
@EnabledIfSystemProperty(named = SimulatorBuilds.DIRECTORY_PROPERTY, matches = ".+")
class ScoringCandidateSimulatorIT {

    private static final Path EXAMPLE =
            Path.of("examples/scoring-candidate/1.0.0").toAbsolutePath();
    private static final JsonMapper JSON = new JsonMapper();
    private static final EffectiveRules BASELINE = EffectiveRules.parse(JSON.readTree(read("effective-rules.json")));

    @Autowired
    private CreateExperimentUseCase createExperiment;

    @Autowired
    private StartRunUseCase startRun;

    @Autowired
    private RunBatchUseCase batch;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private RunCatalog catalog;

    @Autowired
    private GetRunReportUseCase reports;

    @DynamicPropertySource
    static void builds(DynamicPropertyRegistry registry) {
        SimulatorBuilds.declare(registry, 3);
        registry.add("workbench.simulator.rules-file", () -> EXAMPLE.resolve("simulator-config.yml"));
        registry.add("workbench.simulator.bundle.rules-digest", BASELINE::digest);
        registry.add("workbench.simulator.bundle.rules-document", () -> EXAMPLE.resolve("effective-rules.json"));
    }

    @Test
    void everyCandidateArmCompletesWithMatchPointsAndAPlacementReport() {
        var play = new SimulatorPlay(createExperiment, startRun, batch, jdbc);
        play.clean();

        var run = play.start(manifest());
        play.drain(run, 1);

        assertThat(catalog.cases(run))
                .as("failures: %s", play.failures(run))
                .hasSize(12)
                .allSatisfy(played -> {
                    assertThat(played.state()).isEqualTo(CaseState.SUCCEEDED);
                    assertThat(played.result().finalScores())
                            .hasSize(3)
                            .allSatisfy(score -> assertThat(score.matchPoints()).isNotNull());
                });
        var report = reports.handle(run);
        assertThat(report.complete()).isTrue();
        assertThat(report.cohorts())
                .filteredOn(cohort ->
                        cohort.key().seatIndex() == null && cohort.key().factionSet() == null)
                .hasSize(4)
                .allSatisfy(cohort -> {
                    assertThat(cohort.eligibleGames()).isEqualTo(3);
                    assertThat(cohort.metrics())
                            .filteredOn(metric -> metric.name().equals("faction_control_win_rate"))
                            .hasSize(3)
                            .allSatisfy(
                                    metric -> assertThat(metric.denominator()).isEqualTo(3));
                    assertThat(cohort.metrics())
                            .filteredOn(metric -> metric.name().equals("faction_win_rate_difference"))
                            .hasSize(3)
                            .extracting(Metric::value)
                            .doesNotContainNull();
                });
    }

    private static JsonNode manifest() {
        var manifest = (ObjectNode) SimulatorBuilds.served(ExperimentManifests.threePlayerSingleSet());
        var template = (ObjectNode) manifest.get("variants").get(0);
        var variants = manifest.putArray("variants");
        var arms = JSON.readTree(read("arms.json"));
        var revision = arms.get("parameterSpaceVersion").asInt();
        var rules = new VariantRules(
                VariantRulesFixtures.spaces(),
                VariantRulesFixtures.catalogOf(
                        new BaselineRulesCatalog.Baseline(read("effective-rules.json"), BASELINE)));
        arms.get("arms").forEach(arm -> {
            var overrides = VariantRules.overridesOf(arm);
            var variant = template.deepCopy()
                    .put("label", arm.get("name").asString())
                    .put(
                            "effectiveRulesDigest",
                            rules.preview(VariantRulesFixtures.ARTIFACT_DIGEST, revision, overrides)
                                    .digest());
            if (!overrides.isEmpty()) {
                variant.put("parameterSpaceVersion", revision);
                variant.set("overrides", arm.get("overrides"));
            }
            variants.add(variant);
        });
        return manifest;
    }

    private static String read(String name) {
        try {
            return Files.readString(EXAMPLE.resolve(name));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
