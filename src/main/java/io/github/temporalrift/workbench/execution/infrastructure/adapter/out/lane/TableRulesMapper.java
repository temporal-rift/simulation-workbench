package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Map;

import io.github.temporalrift.workbench.execution.domain.run.CaseRules;
import io.github.temporalrift.workbench.policy.domain.observation.StandingsFormat;
import io.github.temporalrift.workbench.policy.domain.observation.TableRules;
import io.github.temporalrift.workbench.policy.domain.observation.TapestryProtection;

/**
 * Reads the paradox and standings rules a case plays under from its effective rules; an absent key keeps the served
 * default. Rules recorded with the retired Tapestry boolean and no protection mode read as the mode it meant.
 */
public final class TableRulesMapper {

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

    /**
     * Reads the policy rules before a lane opens an execution context.
     *
     * @throws IllegalArgumentException naming an invalid or conflicting rule
     */
    public static TableRules of(CaseRules rules) {
        var properties = rules.properties();
        var defaults = TableRules.DEFAULTS;
        var retired = properties.get(RETIRED_TAPESTRY) == null ? null : bool(properties, RETIRED_TAPESTRY, false);
        return new TableRules(
                        bool(properties, CONTEST, defaults.detonateContestsStabilize()),
                        integer(properties, STABILIZED, defaults.stabilizeDelta()),
                        integer(properties, DETONATED, defaults.detonateDelta()),
                        integer(properties, CASCADE, defaults.cascadePenalty()),
                        retired,
                        optionalInteger(properties, CHAIN_LENGTH),
                        optionalInteger(properties, MAX_CASCADED),
                        choice(properties, PROTECTION, TapestryProtection.class),
                        bool(properties, CHAIN_CONFLICT, defaults.chainConflictOn()),
                        choice(properties, STANDINGS, StandingsFormat.class))
                .effective();
    }

    private static <E extends Enum<E>> E choice(Map<String, Object> properties, String key, Class<E> type) {
        var value = properties.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof String text) {
            try {
                return Enum.valueOf(type, text.strip());
            } catch (IllegalArgumentException ignored) {
                // Both an unknown name and a wrong type get the allow-list.
            }
        }
        throw new IllegalArgumentException(key + " must be one of " + Arrays.toString(type.getEnumConstants()));
    }

    private static Integer optionalInteger(Map<String, Object> properties, String key) {
        var value = properties.get(key);
        if (value == null) {
            return null;
        }
        try {
            return switch (value) {
                case Number number -> new BigDecimal(number.toString()).intValueExact();
                case String text -> Integer.parseInt(text.strip());
                default -> throw new IllegalArgumentException(key + " must be a 32-bit integer");
            };
        } catch (NumberFormatException | ArithmeticException e) {
            throw new IllegalArgumentException(key + " must be a 32-bit integer", e);
        }
    }

    private static boolean bool(Map<String, Object> properties, String key, boolean fallback) {
        return switch (properties.get(key)) {
            case null -> fallback;
            case Boolean value -> value;
            case String text when text.strip().equalsIgnoreCase("true") -> true;
            case String text when text.strip().equalsIgnoreCase("false") -> false;
            default -> throw new IllegalArgumentException(key + " must be true or false");
        };
    }

    private static int integer(Map<String, Object> properties, String key, int fallback) {
        var value = optionalInteger(properties, key);
        return value == null ? fallback : value;
    }
}
