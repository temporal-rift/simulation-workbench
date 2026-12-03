package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.execution.domain.run.CaseRules;
import io.github.temporalrift.workbench.policy.domain.observation.StandingsFormat;
import io.github.temporalrift.workbench.policy.domain.observation.TableRules;
import io.github.temporalrift.workbench.policy.domain.observation.TapestryProtection;

class TableRulesMapperTest {

    private static CaseRules rules(Map<String, Object> properties) {
        return new CaseRules(new TreeMap<>(properties), "a".repeat(64));
    }

    @Test
    void theFiveRulesAreReadFromTheirServedKeys() {
        var rules = TableRulesMapper.of(rules(Map.of(
                "game.rules.paradox.detonate-contests-stabilize",
                false,
                "game.rules.scoring.score-deltas.PARADOX_STABILIZED",
                -1,
                "game.rules.scoring.score-deltas.PARADOX_DETONATED",
                -3,
                "game.rules.scoring.score-deltas.PARADOX_CASCADE_PENALTY",
                -4,
                "game.rules.tapestry.protection",
                "BLOCKS_ERASURE",
                "game.rules.paradox.chain-conflict",
                false,
                "game.rules.standings.format",
                "ERA_PLACEMENT")));

        assertThat(rules)
                .isEqualTo(new TableRules(false, -1, -3, -4, TapestryProtection.BLOCKS_ERASURE)
                        .with(false, StandingsFormat.ERA_PLACEMENT));
    }

    @Test
    void theRetiredTapestryBooleanReadsAsTheModeItMeant() {
        assertThat(TableRulesMapper.of(rules(Map.of("game.rules.tapestry-absorbs-chain-conflict", true)))
                        .protection())
                .isEqualTo(TapestryProtection.ABSORBS);
        assertThat(TableRulesMapper.of(rules(Map.of("game.rules.tapestry-absorbs-chain-conflict", false)))
                        .protection())
                .isEqualTo(TapestryProtection.CONFLICT_STANDS);
    }

    @Test
    void conflictingTapestryRulesAreRefused() {
        var conflicting =
                rules(Map.of(TableRulesMapper.RETIRED_TAPESTRY, true, TableRulesMapper.PROTECTION, "CONFLICT_STANDS"));

        assertThatThrownBy(() -> TableRulesMapper.of(conflicting))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(TableRulesMapper.RETIRED_TAPESTRY)
                .hasMessageContaining(TableRulesMapper.PROTECTION);
    }

    @Test
    void invalidRuleValuesNameTheirKeys() {
        var invalid = Map.<String, Object>of(
                TableRulesMapper.PROTECTION,
                1,
                TableRulesMapper.STANDINGS,
                "total",
                TableRulesMapper.CONTEST,
                "yes",
                TableRulesMapper.CHAIN_CONFLICT,
                1,
                TableRulesMapper.RETIRED_TAPESTRY,
                "yes",
                TableRulesMapper.STABILIZED,
                "NaN",
                TableRulesMapper.DETONATED,
                Double.POSITIVE_INFINITY,
                TableRulesMapper.CHAIN_LENGTH,
                2.5,
                TableRulesMapper.MAX_CASCADED,
                2147483648L);

        invalid.forEach((key, value) -> {
            var properties = rules(Map.of(key, value));
            assertThatThrownBy(() -> TableRulesMapper.of(properties))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(key);
        });
    }

    @Test
    void validTextFlagsDoNotFallBackToFalse() {
        var rules = TableRulesMapper.of(
                rules(Map.of(TableRulesMapper.CHAIN_CONFLICT, " True ", TableRulesMapper.CONTEST, " false ")));

        assertThat(rules.chainConflictOn()).isTrue();
        assertThat(rules.detonateContestsStabilize()).isFalse();
    }

    @Test
    void theChainLengthAndTheCollapseLimitAreReadWhenTheCaseSaysThem() {
        var rules = TableRulesMapper.of(rules(Map.of(
                "game.rules.victory.weaver-chain-length",
                5,
                "game.rules.max-cascaded-paradoxes",
                new BigDecimal("4.0"))));

        assertThat(rules.chainLength()).isEqualTo(5);
        assertThat(rules.collapseLimit()).isEqualTo(4);
    }

    @Test
    void aCaseThatLeavesThemOutReadsTheParameterSpaceBaselines() {
        var rules = TableRulesMapper.of(rules(Map.of()));

        assertThat(rules.weaverChainLength()).isNull();
        assertThat(rules.maxCascadedParadoxes()).isNull();
        assertThat(rules.chainLength()).isEqualTo(4);
        assertThat(rules.collapseLimit()).isEqualTo(3);
    }

    @Test
    void numbersAreReadWhateverTheirJsonType() {
        var rules = TableRulesMapper.of(rules(Map.of(
                "game.rules.scoring.score-deltas.PARADOX_DETONATED",
                new BigDecimal("-2.0"),
                "game.rules.scoring.score-deltas.PARADOX_CASCADE_PENALTY",
                -3.0)));

        assertThat(rules.detonateDelta()).isEqualTo(-2);
        assertThat(rules.cascadePenalty()).isEqualTo(-3);
    }

    @Test
    void aRuleTheCaseLeavesOutKeepsTheServedDefault() {
        var rules = TableRulesMapper.of(rules(Map.of("game.rules.scoring.score-deltas.PARADOX_STABILIZED", -1)));

        assertThat(rules.stabilizeDelta()).isEqualTo(-1);
        assertThat(rules.detonateContestsStabilize()).isEqualTo(TableRules.DEFAULTS.detonateContestsStabilize());
        assertThat(rules.detonateDelta()).isEqualTo(TableRules.DEFAULTS.detonateDelta());
        assertThat(rules.cascadePenalty()).isEqualTo(TableRules.DEFAULTS.cascadePenalty());
        assertThat(rules.protection()).isEqualTo(TableRules.DEFAULTS.protection());
        assertThat(rules.chainConflictOn()).isTrue();
        assertThat(rules.standings()).isEqualTo(StandingsFormat.TOTAL);
    }

    @Test
    void aCaseWithoutAnyOfTheKeysPlaysTheServedDefaults() {
        assertThat(TableRulesMapper.of(rules(Map.of()))).isEqualTo(TableRules.DEFAULTS);
    }

    @Test
    void theKeysAreTheOnesTheServicesBind() {
        assertThat(TableRulesMapper.CONTEST).isEqualTo("game.rules.paradox.detonate-contests-stabilize");
        assertThat(TableRulesMapper.STABILIZED).isEqualTo("game.rules.scoring.score-deltas.PARADOX_STABILIZED");
        assertThat(TableRulesMapper.DETONATED).isEqualTo("game.rules.scoring.score-deltas.PARADOX_DETONATED");
        assertThat(TableRulesMapper.CASCADE).isEqualTo("game.rules.scoring.score-deltas.PARADOX_CASCADE_PENALTY");
        assertThat(TableRulesMapper.PROTECTION).isEqualTo("game.rules.tapestry.protection");
        assertThat(TableRulesMapper.RETIRED_TAPESTRY).isEqualTo("game.rules.tapestry-absorbs-chain-conflict");
        assertThat(TableRulesMapper.CHAIN_CONFLICT).isEqualTo("game.rules.paradox.chain-conflict");
        assertThat(TableRulesMapper.STANDINGS).isEqualTo("game.rules.standings.format");
    }
}
