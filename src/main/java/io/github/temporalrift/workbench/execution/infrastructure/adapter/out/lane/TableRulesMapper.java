package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane;

import java.util.Map;

import io.github.temporalrift.workbench.execution.domain.run.CaseRules;
import io.github.temporalrift.workbench.policy.domain.observation.StandingsFormat;
import io.github.temporalrift.workbench.policy.domain.observation.TableRules;
import io.github.temporalrift.workbench.policy.domain.observation.TapestryProtection;

/**
 * Reads the paradox and standings rules a case plays under from its effective rules; an absent key keeps the served
 * default. Rules recorded with the retired Tapestry boolean and no protection mode read as the mode it meant.
 */
final class TableRulesMapper {

    static final String CONTEST = "game.rules.paradox.detonate-contests-stabilize";
    static final String STABILIZED = "game.rules.scoring.score-deltas.PARADOX_STABILIZED";
    static final String DETONATED = "game.rules.scoring.score-deltas.PARADOX_DETONATED";
    static final String CASCADE = "game.rules.scoring.score-deltas.PARADOX_CASCADE_PENALTY";
    static final String PROTECTION = TapestryProtection.KEY;
    static final String RETIRED_TAPESTRY = TapestryProtection.RETIRED_KEY;
    static final String CHAIN_CONFLICT = "game.rules.paradox.chain-conflict";
    static final String STANDINGS = StandingsFormat.KEY;
    static final String CHAIN_LENGTH = "game.rules.victory.weaver-chain-length";
    static final String MAX_CASCADED = "game.rules.max-cascaded-paradoxes";

    private TableRulesMapper() {}

    static TableRules of(CaseRules rules) {
        var properties = rules.properties();
        var defaults = TableRules.DEFAULTS;
        return new TableRules(
                        bool(properties, CONTEST, defaults.detonateContestsStabilize()),
                        integer(properties, STABILIZED, defaults.stabilizeDelta()),
                        integer(properties, DETONATED, defaults.detonateDelta()),
                        integer(properties, CASCADE, defaults.cascadePenalty()),
                        protection(properties),
                        optionalInteger(properties, CHAIN_LENGTH),
                        optionalInteger(properties, MAX_CASCADED))
                .with(
                        bool(properties, CHAIN_CONFLICT, defaults.chainConflictOn()),
                        properties.get(STANDINGS) == null
                                ? defaults.standings()
                                : StandingsFormat.valueOf(
                                        properties.get(STANDINGS).toString()));
    }

    private static TapestryProtection protection(Map<String, Object> properties) {
        var mode = properties.get(PROTECTION);
        if (mode != null) {
            return TapestryProtection.valueOf(mode.toString());
        }
        var retired = properties.get(RETIRED_TAPESTRY);
        return retired == null
                ? TableRules.DEFAULTS.protection()
                : TapestryProtection.ofRetired(Boolean.parseBoolean(retired.toString()));
    }

    private static Integer optionalInteger(Map<String, Object> properties, String key) {
        var value = properties.get(key);
        return value == null ? null : (int) Math.round(Double.parseDouble(value.toString()));
    }

    private static boolean bool(Map<String, Object> properties, String key, boolean fallback) {
        var value = properties.get(key);
        return value == null ? fallback : Boolean.parseBoolean(value.toString());
    }

    private static int integer(Map<String, Object> properties, String key, int fallback) {
        var value = properties.get(key);
        return value == null ? fallback : (int) Math.round(Double.parseDouble(value.toString()));
    }
}
