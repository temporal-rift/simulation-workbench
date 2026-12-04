package io.github.temporalrift.workbench.policy.domain.observation;

/**
 * The paradox and standings rules a table plays under: public knowledge for every player, since the rules are announced
 * before the game. A policy weighs what clearing or tearing a paradox costs it with these values.
 *
 * @param detonateContestsStabilize whether Detonate outnumbering Stabilize lets a paradox cascade
 * @param stabilizeDelta the score delta a player's effective Stabilize records
 * @param detonateDelta the extra score delta each detonator records on a contested cascade
 * @param cascadePenalty the score delta every player records when an event cascades
 * @param tapestryAbsorbsChainConflict the retired Tapestry boolean, set only on an observation recorded before the
 *     protection mode existed, so that it reads back as it was written; null otherwise
 * @param weaverChainLength the confirmed links that complete a Weaver chain, null when the case does not say
 * @param maxCascadedParadoxes the distinct cascaded events that collapse the timeline, null when the case does not say
 * @param tapestryProtection what an armed Tapestry does to an Annihilate on its link, null when the observation does
 *     not say
 * @param chainConflict whether an Annihilate on a pending link raises a Chain Conflict, null when the observation does
 *     not say
 * @param standingsFormat how the game ranks its players, null when the observation does not say
 */
public record TableRules(
        boolean detonateContestsStabilize,
        int stabilizeDelta,
        int detonateDelta,
        int cascadePenalty,
        Boolean tapestryAbsorbsChainConflict,
        Integer weaverChainLength,
        Integer maxCascadedParadoxes,
        TapestryProtection tapestryProtection,
        Boolean chainConflict,
        StandingsFormat standingsFormat) {

    public TableRules {
        if (tapestryAbsorbsChainConflict != null
                && tapestryProtection != null
                && TapestryProtection.ofRetired(tapestryAbsorbsChainConflict) != tapestryProtection) {
            throw new IllegalArgumentException(
                    TapestryProtection.RETIRED_KEY + " conflicts with " + TapestryProtection.KEY);
        }
    }

    /** Chain length the parameter space starts from, used when a case's rules leave it out. */
    public static final int DEFAULT_WEAVER_CHAIN_LENGTH = 4;

    /** Collapse limit the parameter space starts from, used when a case's rules leave it out. */
    public static final int DEFAULT_MAX_CASCADED_PARADOXES = 3;

    /** Rules with the given protection mode, Chain Conflict on and total standings. */
    public TableRules(
            boolean detonateContestsStabilize,
            int stabilizeDelta,
            int detonateDelta,
            int cascadePenalty,
            TapestryProtection tapestryProtection,
            Integer weaverChainLength,
            Integer maxCascadedParadoxes) {
        this(
                detonateContestsStabilize,
                stabilizeDelta,
                detonateDelta,
                cascadePenalty,
                null,
                weaverChainLength,
                maxCascadedParadoxes,
                tapestryProtection,
                true,
                StandingsFormat.TOTAL);
    }

    /** Rules that do not say the chain length or the collapse limit. */
    public TableRules(
            boolean detonateContestsStabilize,
            int stabilizeDelta,
            int detonateDelta,
            int cascadePenalty,
            TapestryProtection tapestryProtection) {
        this(detonateContestsStabilize, stabilizeDelta, detonateDelta, cascadePenalty, tapestryProtection, null, null);
    }

    /** The confirmed links that complete a chain, or the parameter space baseline when the rules leave it out. */
    public int chainLength() {
        return weaverChainLength == null ? DEFAULT_WEAVER_CHAIN_LENGTH : weaverChainLength;
    }

    /** The distinct cascaded events that collapse the timeline, or the baseline when the rules leave it out. */
    public int collapseLimit() {
        return maxCascadedParadoxes == null ? DEFAULT_MAX_CASCADED_PARADOXES : maxCascadedParadoxes;
    }

    /**
     * The Tapestry protection mode: the announced one, else the one the retired boolean meant, else the served
     * default.
     */
    public TapestryProtection protection() {
        if (tapestryProtection != null) {
            return tapestryProtection;
        }
        return tapestryAbsorbsChainConflict == null
                ? TapestryProtection.CONFLICT_STANDS
                : TapestryProtection.ofRetired(tapestryAbsorbsChainConflict);
    }

    /** Whether an Annihilate on a pending link raises a Chain Conflict. Recordings that omit it predate the switch. */
    public boolean chainConflictOn() {
        return chainConflict == null || chainConflict;
    }

    /** How the game ranks its players. Recordings that omit the format used total standings. */
    public StandingsFormat standings() {
        return standingsFormat == null ? StandingsFormat.TOTAL : standingsFormat;
    }

    /**
     * These rules as a policy reads them: the protection mode, the Chain Conflict switch and the standings format
     * resolved, and no retired boolean. Two rules a policy cannot tell apart have equal effective rules.
     */
    public TableRules effective() {
        if (tapestryAbsorbsChainConflict == null
                && tapestryProtection != null
                && chainConflict != null
                && standingsFormat != null) {
            return this;
        }
        return new TableRules(
                detonateContestsStabilize,
                stabilizeDelta,
                detonateDelta,
                cascadePenalty,
                null,
                weaverChainLength,
                maxCascadedParadoxes,
                protection(),
                chainConflictOn(),
                standings());
    }

    /** These rules with the given Chain Conflict switch and standings format. */
    public TableRules with(boolean chainConflictOn, StandingsFormat format) {
        return new TableRules(
                detonateContestsStabilize,
                stabilizeDelta,
                detonateDelta,
                cascadePenalty,
                tapestryAbsorbsChainConflict,
                weaverChainLength,
                maxCascadedParadoxes,
                tapestryProtection,
                chainConflictOn,
                format);
    }

    /**
     * The values the configuration server serves, used when a case's rules leave a value out. The Stabilize delta is
     * deliberately 0 here, while the game's own fallback for an unconfigured deployment is -1: a policy plays the rules
     * the lanes serve, so this is not the place to align the two.
     */
    public static final TableRules DEFAULTS = new TableRules(true, 0, -1, -2, TapestryProtection.CONFLICT_STANDS);
}
