package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.List;
import java.util.UUID;

import io.github.temporalrift.workbench.policy.domain.observation.DealtCard;
import io.github.temporalrift.workbench.shared.game.CardType;

/** Bounded estimate under the measured rules. An inward Swing spends weight at its source only once. */
final class TransferSequence {
    private final int target;
    private final int[] weights;
    private final int[] references;

    TransferSequence(int target, int[] weights, int[] references) {
        this.target = target;
        this.weights = weights;
        this.references = references;
    }

    private static final int CEILING = 90;

    boolean leads() {
        for (int reference : references) {
            if (weights[target] <= weights[reference]) {
                return false;
            }
        }
        return true;
    }

    TransferSequence move(int amount, int source) {
        int gain = Math.min(amount, CEILING - weights[target]);
        if (source >= 0) {
            gain = Math.min(gain, weights[source]);
        }
        if (gain <= 0) {
            return this;
        }
        int[] next = weights.clone();
        next[target] += gain;
        if (source >= 0) {
            next[source] -= gain;
        }
        return new TransferSequence(target, next, references);
    }

    static int magnitude(DealtCard card) {
        int grade = card.grade().ordinal() + 1;
        return switch (card.type()) {
            case PUSH -> 10 * grade;
            case SWING -> 15 * grade;
            default -> 0;
        };
    }

    /** At most two remaining rounds after the candidate card. Try each distinct order until a lead is feasible. */
    boolean reachable(List<DealtCard> cards, UUID spent, int slots) {
        if (leads()) {
            return true;
        }
        if (slots == 0) {
            return false;
        }
        for (var card : cards) {
            if (!card.cardInstanceId().equals(spent) && follow(card, cards, spent, slots)) {
                return true;
            }
        }
        return false;
    }

    private boolean follow(DealtCard card, List<DealtCard> cards, UUID spent, int slots) {
        if (card.type() != CardType.SWING) {
            return move(magnitude(card), -1).canFinish(card, cards, spent, slots);
        }
        for (int source = 0; source < weights.length; source++) {
            if (source != target
                    && weights[source] > 0
                    && move(magnitude(card), source).canFinish(card, cards, spent, slots)) {
                return true;
            }
        }
        return false;
    }

    private boolean canFinish(DealtCard card, List<DealtCard> cards, UUID spent, int slots) {
        if (leads()) {
            return true;
        }
        if (slots < 2) {
            return false;
        }
        for (var other : cards) {
            if (!other.cardInstanceId().equals(spent)
                    && !other.cardInstanceId().equals(card.cardInstanceId())
                    && follow(other, cards, spent, 1)) {
                return true;
            }
        }
        return false;
    }
}
