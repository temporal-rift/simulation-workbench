package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial.Forecast;
import io.github.temporalrift.workbench.policy.domain.observation.PlayableSpecial.ReservationOption;
import io.github.temporalrift.workbench.shared.game.Faction;

/** Ranks only the alternatives in this participant's private preview. */
enum ReservationPolicy {
    FIRST_MAXIMUM,
    CONSERVATIVE,
    ADAPTIVE,
    DECLINE;

    Target choose(EntitledObservation view, Forecast forecast) {
        if (forecast.previewOnly()) {
            return new Target.Preview(null);
        }
        if (this == DECLINE) {
            return null;
        }
        var options = forecast.reservations();
        if (options.size() == 1 && options.getFirst().printedWeight() == null) {
            var recorded = options.getFirst();
            return new Target.Reservation(recorded.catalogEventId(), recorded.outcomeIndex());
        }
        boolean avoidFavorite = this == CONSERVATIVE || (this == ADAPTIVE && highExposure(view));
        var candidates = avoidFavorite ? lessExposedLeaders(options) : options;
        return candidates.stream()
                .max(Comparator.comparingInt(ReservationOption::printedWeight))
                .map(option -> new Target.Reservation(option.catalogEventId(), option.outcomeIndex()))
                .orElse(null);
    }

    private static List<ReservationOption> lessExposedLeaders(List<ReservationOption> options) {
        var leaders = new HashMap<UUID, Integer>();
        int maximum = 0;
        for (var option : options) {
            leaders.merge(option.catalogEventId(), option.printedWeight(), Math::max);
            maximum = Math.max(maximum, option.printedWeight());
        }
        int exposed = maximum;
        return options.stream()
                .filter(o -> o.printedWeight() < exposed && o.printedWeight().equals(leaders.get(o.catalogEventId())))
                .toList();
    }

    private static boolean highExposure(EntitledObservation view) {
        var board = view.board();
        int identified = board.declarations().isEmpty() ? 0 : 1;
        if (board.chain() != null
                && (board.chain().pendingLink() != null || board.chain().confirmedLinks() > 0)) {
            identified++;
        }
        // Distinct factions, uniform among unknowns. Avoid the favorite at two chances in three.
        int seats = view.otherPlayerIds().size() - identified;
        int roles = Faction.values().length - 1 - identified;
        return seats * 3 >= roles * 2;
    }
}
