package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import io.github.temporalrift.workbench.policy.domain.decision.BotPolicy;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow.ActionRound;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.port.out.DecisionTimings.Opportunity;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.text.Sha256;

/**
 * The baseline bundles include independent and joint decision strategies. Each artifact
 * digest hashes the bundle id, version and behavior revision, so a changed behavior needs a new revision. A criterion
 * names a policy by its id only and resolves it to the one bundle of that id.
 */
public final class BaselinePolicies {

    public static final String RANDOM_ID = "random";
    public static final String FACTION_GREEDY_ID = "faction-greedy";
    public static final String FACTION_SPREAD_ID = "faction-spread";
    public static final String VERSION = "1.0.0";

    /**
     * The behavior revision of each bundle. Bump a bundle's revision whenever what it decides changes: its pinning
     * test in {@code BundleBehaviorPinningTest} fails until the revision and the recorded hash move together. The
     * paradox layer and the recipe are shared by {@code faction-greedy} and {@code faction-spread}, so a change there
     * bumps both.
     */
    static final String RANDOM_REVISION = "5";

    static final String FACTION_GREEDY_REVISION = "6";
    static final String FACTION_SPREAD_REVISION = "6";
    static final String FACTION_UTILITY_REVISION = "3";
    static final String SPECIALIST_REVISION = "1-" + FACTION_UTILITY_REVISION + "-" + FACTION_SPREAD_REVISION;

    public static final PolicyBundle RANDOM = bundle(
            RANDOM_ID,
            RANDOM_REVISION,
            "Seeded choice per open slot, including leaving a slot empty or declining a declaration.",
            new RandomPolicy());
    public static final PolicyBundle FACTION_GREEDY = bundle(
            FACTION_GREEDY_ID,
            FACTION_GREEDY_REVISION,
            "Reads public bands, skips wasted actions and specials the table reports unavailable, backs its own"
                    + " commitment, plays its faction's counters and chooses paradox cards by its stake and the"
                    + " table's costs.",
            new FactionGreedyPolicy());
    public static final PolicyBundle FACTION_SPREAD = bundle(
            FACTION_SPREAD_ID,
            FACTION_SPREAD_REVISION,
            "Plays the faction-greedy recipe with its bets spread over the era's events by favorite weight, the"
                    + " Prophet naming the runner-up half the time, the Eraser annihilating a drawn favorite, no"
                    + " push toward the public pending link, and Detonate to break a leading chain or finish a"
                    + " collapse.",
            new FactionSpreadPolicy());

    public static final String FACTION_UTILITY_ID = "faction-utility";
    public static final PolicyBundle FACTION_UTILITY = bundle(
            FACTION_UTILITY_ID,
            FACTION_UTILITY_REVISION,
            "Ranks complete plans using visible threats, commitments and available card support.",
            new JointUtilityPolicy());

    public static final String SPECIALIST_ID = "faction-specialist";

    public static Opportunity movement(EntitledObservation view, ActionRound round) {
        return PlanUtility.movement(view, round);
    }

    public static final PolicyBundle SPECIALIST = bundle(
            SPECIALIST_ID,
            SPECIALIST_REVISION,
            "Uses spread for Prophets and Weavers and joint utility for the other factions.",
            new FactionSpecialist(Map.of(
                    Faction.ACTIVISTS, FACTION_UTILITY.policy(),
                    Faction.ERASERS, FACTION_UTILITY.policy(),
                    Faction.PROPHETS, FACTION_SPREAD.policy(),
                    Faction.REVISIONISTS, FACTION_UTILITY.policy(),
                    Faction.WEAVERS, FACTION_SPREAD.policy())));

    public static final String REVERSAL_ID = "faction-reversal";
    public static final PolicyBundle REVERSAL = bundle(
            REVERSAL_ID,
            "1-" + FACTION_UTILITY_REVISION,
            "Plans Revisionist transfers across the remaining hand and uses joint utility for other factions.",
            new JointUtilityPolicy(JointUtilityPolicy.Planning.REVERSAL));

    public static final String MONTE_CARLO_ID = "faction-monte-carlo";
    public static final PolicyBundle MONTE_CARLO = bundle(
            MONTE_CARLO_ID,
            "2-" + REVERSAL.revision(),
            "Samples rival support for Revisionist transfers and uses joint utility for the other factions.",
            new JointUtilityPolicy(JointUtilityPolicy.Planning.MONTE_CARLO));

    public static final String ANTICIPATION_ID = "faction-anticipation";
    public static final PolicyBundle ANTICIPATION = bundle(
            ANTICIPATION_ID,
            "1-" + MONTE_CARLO.revision(),
            "Estimates rival pressure on declarations, erasures, predictions, chain links and reversals.",
            new JointUtilityPolicy(JointUtilityPolicy.Planning.ANTICIPATION));

    public static final PolicyBundle SELECTOR = bundle(
            "faction-selector",
            String.join(
                    "-",
                    "1",
                    FACTION_UTILITY.revision(),
                    ANTICIPATION.revision(),
                    MONTE_CARLO.revision(),
                    FACTION_UTILITY.revision()),
            "Uses Utility for Activists and Weavers, Anticipation for Erasers and Prophets,"
                    + " and Monte Carlo for Revisionists.",
            new FactionSpecialist(Map.of(
                    Faction.ACTIVISTS, FACTION_UTILITY.policy(),
                    Faction.ERASERS, ANTICIPATION.policy(),
                    Faction.PROPHETS, ANTICIPATION.policy(),
                    Faction.REVISIONISTS, MONTE_CARLO.policy(),
                    Faction.WEAVERS, FACTION_UTILITY.policy())));

    public static final PolicyBundle UTILITY_THREAD = bundle(
            "faction-utility-thread",
            "1-" + ANTICIPATION.revision(),
            "Uses Anticipation with Utility scoring for Thread alone.",
            new JointUtilityPolicy(JointUtilityPolicy.Planning.UTILITY_THREAD));

    private static PolicyBundle reservation(String id, String description, ReservationPolicy policy) {
        return bundle(
                id,
                "1-" + ANTICIPATION.revision(),
                description,
                new JointUtilityPolicy(JointUtilityPolicy.Planning.ANTICIPATION, policy));
    }

    private static final List<PolicyBundle> ALL = List.of(
            RANDOM,
            FACTION_GREEDY,
            FACTION_SPREAD,
            FACTION_UTILITY,
            SPECIALIST,
            REVERSAL,
            MONTE_CARLO,
            ANTICIPATION,
            SELECTOR,
            UTILITY_THREAD,
            bundle(
                    "revisionist-rounds",
                    "1-" + MONTE_CARLO.revision(),
                    "Estimates decisive transfers over the remaining rounds.",
                    new JointUtilityPolicy(JointUtilityPolicy.Planning.ERA)),
            reservation(
                    "reserve-conservative", "Avoids reserving the global favorite.", ReservationPolicy.CONSERVATIVE),
            reservation("reserve-adaptive", "Estimates erasure exposure before reserving.", ReservationPolicy.ADAPTIVE),
            reservation(
                    "reserve-decline", "Declines reservations and keeps other options.", ReservationPolicy.DECLINE));

    private BaselinePolicies() {}

    public static List<PolicyBundle> all() {
        return ALL;
    }

    public static Optional<PolicyBundle> find(String id, String version) {
        return ALL.stream()
                .filter(bundle -> bundle.id().equals(id) && bundle.version().equals(version))
                .findFirst();
    }

    /** The one bundle of a policy id. */
    public static Optional<PolicyBundle> find(String id) {
        return ALL.stream().filter(bundle -> bundle.id().equals(id)).findFirst();
    }

    private static PolicyBundle bundle(String id, String revision, String description, BotPolicy policy) {
        return new PolicyBundle(
                id,
                VERSION,
                revision,
                Sha256.hexUtf8(id + "|" + VERSION + "|" + revision),
                description,
                policy.supportsRoundPlans() ? policy : new RoundPlanPolicy(policy));
    }
}
