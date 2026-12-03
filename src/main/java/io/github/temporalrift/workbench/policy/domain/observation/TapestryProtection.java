package io.github.temporalrift.workbench.policy.domain.observation;

/**
 * What an armed Tapestry does to an Annihilate on its protected pending link, as {@code game.rules.tapestry.protection}
 * announces it.
 */
public enum TapestryProtection {

    /** The Annihilate stands as a Chain Conflict; the link stays pending and a Reweave may move it. */
    CONFLICT_STANDS,

    /** Tapestry absorbs the Annihilate outright and the link clears. */
    ABSORBS,

    /** The Annihilate is blocked: the outcome is not erased and the link stays pending. */
    BLOCKS_ERASURE;

    /** The rules key that names the mode. */
    public static final String KEY = "game.rules.tapestry.protection";

    /** The retired boolean the mode replaced. */
    public static final String RETIRED_KEY = "game.rules.tapestry-absorbs-chain-conflict";

    /** The mode the retired boolean meant: {@code true} absorbs, {@code false} lets the conflict stand. */
    public static TapestryProtection ofRetired(boolean absorbsChainConflict) {
        return absorbsChainConflict ? ABSORBS : CONFLICT_STANDS;
    }
}
