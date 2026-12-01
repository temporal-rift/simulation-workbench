package io.github.temporalrift.workbench.analysis.domain.scoring;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.temporalrift.workbench.shared.game.EndReason;

/**
 * Replays a recorded game under a scoring engine, era by era: every score reason a seat recorded in an era is scored
 * one by one (an exclusive group crediting once), the seat-era's score is floored by the engine's minimum, its bet
 * outcome then ends the runs of the escalations that reset on it, and the race is judged after the engine's last era.
 *
 * <p>The race is won by the highest total of the era scores, or, with era placement, by the highest match points:
 * each era's positive scores are ranked, tied seats share the awards of the places they occupy, and the match points
 * accumulate exactly.
 */
public final class Rescorer {

    /** The least common multiple of the possible number of sharing winners, 1 to 5. */
    public static final int SHARE_UNITS = 60;

    private final ScoringEngine engine;
    private final SeatScore.Pricing pricing;
    private final Map<String, Integer> groupOf = new HashMap<>();

    public Rescorer(ScoringEngine engine) {
        this.engine = engine;
        this.pricing = new SeatScore.Pricing(engine);
        for (var group = 0; group < engine.exclusiveGroups().size(); group++) {
            for (var reason : engine.exclusiveGroups().get(group).reasons()) {
                groupOf.put(reason, group);
            }
        }
    }

    /** What the engine's race makes of a recorded game. */
    public sealed interface Verdict {

        /**
         * The race ended in {@code era}; each seat's win share is in {@link #SHARE_UNITS}ths.
         *
         * @param placement what era placement adds, or {@code null} for a highest-total race
         */
        record Judged(int era, List<Integer> shares, Placement placement) implements Verdict {

            public Judged {
                shares = List.copyOf(shares);
            }

            public Judged(int era, List<Integer> shares) {
                this(era, shares, null);
            }
        }

        /** The race would outlast the recorded game, so it cannot be judged. */
        record Truncated() implements Verdict {}
    }

    /**
     * What era placement reports beside the highest-total control on the same priced era scores.
     *
     * @param controlShares each seat's win share of the highest-total race, in {@link #SHARE_UNITS}ths
     * @param matchUnits each seat's cumulative match points, in {@link #SHARE_UNITS}ths of a point
     */
    public record Placement(List<Integer> controlShares, List<Long> matchUnits) {

        public Placement {
            controlShares = List.copyOf(controlShares);
            matchUnits = List.copyOf(matchUnits);
        }

        /** Whether the highest cumulative match points are not a whole number. */
        public boolean fractional() {
            return matchUnits.stream().mapToLong(Long::longValue).max().orElse(0) % SHARE_UNITS != 0;
        }
    }

    /**
     * @param finalEra the last era of the game's arc
     * @throws IllegalArgumentException when a recorded reason is not priced by the engine
     */
    public Verdict judge(RecordedGame game, int finalEra) {
        var seatCount = game.factions().size();
        var scores = new SeatScore[seatCount];
        Arrays.setAll(scores, seat -> new SeatScore(pricing));
        var match = new long[seatCount];
        var last = Math.min(game.eras(), engine.maxEras());
        for (var era = 1; era <= last; era++) {
            var eraScores = new long[seatCount];
            for (var seat = 0; seat < seatCount; seat++) {
                var recorded = game.seats().get(seat).get(era - 1);
                eraScores[seat] = score(scores[seat], recorded.reasons());
                scores[seat].endEra(recorded.outcome());
            }
            if (engine.standings().placement()) {
                award(eraScores, match);
            }
            if (era == engine.maxEras()) {
                return judged(era, scores, match);
            }
        }
        if (game.eras() >= 1 && (game.eras() == finalEra || game.endReason() == EndReason.TIMELINE_COLLAPSED)) {
            return judged(game.eras(), scores, match);
        }
        return new Verdict.Truncated();
    }

    /** Prices the era's reasons into the seat's total and returns the era score after the floor, in millionths. */
    private long score(SeatScore seat, List<String> reasons) {
        var before = seat.total();
        credited(reasons).forEach(seat::occurrence);
        var priced = seat.total() - before;
        var floor = engine.minimumEraScore();
        if (floor != null && priced < floor * SeatScore.UNITS) {
            seat.addUnits(floor * SeatScore.UNITS - priced);
            priced = floor * SeatScore.UNITS;
        }
        return priced;
    }

    /** The occurrences that score: of each exclusive group only its first listed reason present, once. */
    private List<String> credited(List<String> reasons) {
        if (groupOf.isEmpty()) {
            return reasons;
        }
        var chosen = new String[engine.exclusiveGroups().size()];
        for (var group = 0; group < chosen.length; group++) {
            chosen[group] = engine.exclusiveGroups().get(group).reasons().stream()
                    .filter(reasons::contains)
                    .findFirst()
                    .orElse(null);
        }
        var credited = new ArrayList<String>();
        var taken = new boolean[chosen.length];
        for (var reason : reasons) {
            var group = groupOf.get(reason);
            if (group == null) {
                credited.add(reason);
            } else if (reason.equals(chosen[group]) && !taken[group]) {
                taken[group] = true;
                credited.add(reason);
            }
        }
        return credited;
    }

    /** Ranks the seats with a positive era score; tied seats share the awards of the places they occupy equally. */
    private void award(long[] eraScores, long[] match) {
        var ranked = new ArrayList<Integer>();
        for (var seat = 0; seat < eraScores.length; seat++) {
            if (eraScores[seat] > 0) {
                ranked.add(seat);
            }
        }
        ranked.sort((a, b) -> Long.compare(eraScores[b], eraScores[a]));
        var awards = engine.standings().awards();
        var place = 0;
        while (place < ranked.size()) {
            var end = place + 1;
            while (end < ranked.size() && eraScores[ranked.get(end)] == eraScores[ranked.get(place)]) {
                end++;
            }
            var sum = 0;
            for (var occupied = place; occupied < end; occupied++) {
                sum += occupied < awards.size() ? awards.get(occupied) : 0;
            }
            var each = (long) sum * (SHARE_UNITS / (end - place));
            for (var tied = place; tied < end; tied++) {
                match[ranked.get(tied)] += each;
            }
            place = end;
        }
    }

    private Verdict.Judged judged(int era, SeatScore[] scores, long[] match) {
        var totals = Arrays.stream(scores).mapToLong(SeatScore::total).toArray();
        if (!engine.standings().placement()) {
            return new Verdict.Judged(era, shares(totals));
        }
        return new Verdict.Judged(
                era,
                shares(match),
                new Placement(shares(totals), Arrays.stream(match).boxed().toList()));
    }

    private static List<Integer> shares(long[] standing) {
        var best = Arrays.stream(standing).max().orElse(0);
        var winners = 0;
        for (var value : standing) {
            winners += value == best ? 1 : 0;
        }
        var shares = new int[standing.length];
        for (var seat = 0; seat < standing.length; seat++) {
            shares[seat] = standing[seat] == best ? SHARE_UNITS / winners : 0;
        }
        return Arrays.stream(shares).boxed().toList();
    }
}
