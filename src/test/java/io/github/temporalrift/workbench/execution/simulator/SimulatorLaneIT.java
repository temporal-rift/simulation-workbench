package io.github.temporalrift.workbench.execution.simulator;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.node.ObjectNode;

import io.github.temporalrift.workbench.TestSecurityConfig;
import io.github.temporalrift.workbench.TestcontainersConfiguration;
import io.github.temporalrift.workbench.execution.application.port.in.RunBatchUseCase;
import io.github.temporalrift.workbench.execution.application.port.in.StartRunUseCase;
import io.github.temporalrift.workbench.execution.infrastructure.serialization.ObservationJson;
import io.github.temporalrift.workbench.experiment.ExperimentManifests;
import io.github.temporalrift.workbench.experiment.VariantRulesFixtures;
import io.github.temporalrift.workbench.experiment.application.port.in.CreateExperimentUseCase;
import io.github.temporalrift.workbench.shared.rules.ParameterValue;

/**
 * One slot hosting the real services: a seeded case reaches an authoritative ending, and replays identically. The first
 * run plays on services the slot just started and the second on the same services after their contexts were closed, so
 * equal digests also show that a closed context leaves nothing that changes the next game.
 */
@SpringBootTest(properties = "workbench.simulator.slots=1")
@ActiveProfiles("test")
@Import({TestcontainersConfiguration.class, TestSecurityConfig.class})
@EnabledIfSystemProperty(named = SimulatorBuilds.DIRECTORY_PROPERTY, matches = ".+")
class SimulatorLaneIT {

    @Autowired
    private CreateExperimentUseCase createExperiment;

    @Autowired
    private StartRunUseCase startRun;

    @Autowired
    private RunBatchUseCase batch;

    @Autowired
    private JdbcTemplate jdbc;

    private SimulatorPlay play;

    @DynamicPropertySource
    static void builds(DynamicPropertyRegistry registry) {
        SimulatorBuilds.declare(registry, 6);
    }

    @BeforeEach
    void cleanRuns() {
        play = new SimulatorPlay(createExperiment, startRun, batch, jdbc);
        play.clean();
    }

    @Test
    void aThreePlayerCaseWithSeedFortyTwoEndsAuthoritativelyAndPlaysTheSameTwice() {
        var manifest = SimulatorBuilds.served(ExperimentManifests.threePlayerSingleSet());

        var first = play.start(manifest);
        play.drain(first, 1);
        var second = play.start(manifest);
        play.drain(second, 1);

        assertThat(play.states(first).values())
                .as("failures: %s", play.failures(first))
                .hasSize(3)
                .containsOnly("SUCCEEDED");
        assertThat(play.states(second).values())
                .as("failures: %s", play.failures(second))
                .hasSize(3)
                .containsOnly("SUCCEEDED");
        assertThat(play.lanes(first)).containsExactly("simulator-1");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM evidence_step
                WHERE window_kind = 'ACTION_ROUND' AND outcome = 'ACCEPTED'
                  AND decision LIKE 'plan:card:%|special:%'
                """, Integer.class))
                .as("accepted plans using both slots")
                .isPositive();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM evidence_step
                WHERE window_kind = 'ACTION_ROUND' AND outcome_code = '400-01'
                """, Integer.class))
                .as("malformed round commands")
                .isZero();
        var digests = play.digestsByCaseKey(first);
        play.digestsByCaseKey(second)
                .forEach((caseKey, digest) -> assertThat(digest)
                        .as("case %s: %s", caseKey, play.divergence(first, second, caseKey))
                        .isEqualTo(digests.get(caseKey)));
    }

    @Test
    void disablingTheDetonateContestReachesEveryBotObservation() {
        var key = "game.rules.paradox.detonate-contests-stabilize";
        var version = VariantRulesFixtures.SPACE_VERSION;
        var effectiveRules = VariantRulesFixtures.variantRules()
                .preview(VariantRulesFixtures.ARTIFACT_DIGEST, version, Map.of(key, ParameterValue.of(false)));
        var manifest = SimulatorBuilds.served(ExperimentManifests.threePlayerSingleSet());
        var variant = (ObjectNode) manifest.get("variants").get(0);
        variant.put("effectiveRulesDigest", effectiveRules.digest());
        variant.put("parameterSpaceVersion", version);
        variant.putObject("overrides").put(key, false);

        var run = play.start(manifest);
        play.drain(run, 1);

        assertThat(play.states(run).values())
                .as("failures: %s", play.failures(run))
                .hasSize(3)
                .containsOnly("SUCCEEDED");
        var observations = jdbc.queryForList("""
                SELECT evidence_step.observation
                FROM evidence_step
                JOIN run_case ON run_case.case_id = evidence_step.scope_id
                WHERE run_case.run_id = ?
                """, String.class, run);
        assertThat(observations).isNotEmpty().allSatisfy(text -> {
            var observation = ObservationJson.parse(text);
            assertThat(observation.tableRules().detonateContestsStabilize()).isFalse();
        });
    }
}
