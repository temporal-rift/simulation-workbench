package io.github.temporalrift.workbench.policy.domain.observation;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import io.github.temporalrift.workbench.shared.game.SpecialAction;

/**
 * A faction special action the participant may submit in the open action round.
 *
 * <p>{@code unavailableReason} is the reason the table reports the special unavailable this round, or null when it
 * reports it available or does not report it. The report is advisory: the game still decides each submission.
 */
public record PlayableSpecial(SpecialAction action, TargetShape shape, String unavailableReason, Forecast forecast) {
    /** The offered writing modes and the seat's own next-era choices in deck order. */
    public record Forecast(
            boolean preview,
            boolean previewOnly,
            boolean write,
            List<ReservationOption> reservations,
            boolean singleTargetRecording) {
        public Forecast(boolean preview, boolean previewOnly, boolean write, List<ReservationOption> reservations) {
            this(preview, previewOnly, write, reservations, false);
        }

        public Forecast {
            reservations = List.copyOf(reservations);
            if (reservations.size() > 1 && reservations.stream().anyMatch(option -> option.printedWeight() == null)) {
                throw new IllegalArgumentException("Comparing reservations requires printed weights");
            }
        }
    }

    /** A replay containing only one recorded coordinate may lack its printed weight. */
    public record ReservationOption(UUID catalogEventId, int outcomeIndex, Integer printedWeight) {
        public ReservationOption {
            Objects.requireNonNull(catalogEventId, "catalogEventId");
            if (outcomeIndex < 0 || (printedWeight != null && (printedWeight < 0 || printedWeight > 100))) {
                throw new IllegalArgumentException("Invalid reservation option");
            }
        }
    }

    public PlayableSpecial(SpecialAction action, TargetShape shape, String unavailableReason) {
        this(action, shape, unavailableReason, null);
    }

    public PlayableSpecial {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(shape, "shape");
    }

    /** A special the table does not report unavailable. */
    public PlayableSpecial(SpecialAction action, TargetShape shape) {
        this(action, shape, null);
    }

    /** Whether the table reports the special unavailable this round. */
    public boolean unavailable() {
        return unavailableReason != null;
    }
}
