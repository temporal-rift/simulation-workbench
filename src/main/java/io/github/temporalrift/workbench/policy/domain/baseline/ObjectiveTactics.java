package io.github.temporalrift.workbench.policy.domain.baseline;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.CandidateGenerator;
import io.github.temporalrift.workbench.policy.domain.decision.PolicyEntropy;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.DealtCard;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.policy.domain.observation.EventView;
import io.github.temporalrift.workbench.policy.domain.observation.OutcomeView;
import io.github.temporalrift.workbench.shared.game.CardType;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.game.SpecialAction;

/** Resolve tactical obligations before falling back to the bundle's general preferences. */
final class ObjectiveTactics {
    private ObjectiveTactics() {}

    static Candidate.PlaySpecial ability(EntitledObservation view, Set<Candidate> refused) {
        if (view.faction() != Faction.WEAVERS) {
            return null;
        }
        var chain = view.board().chain();
        var pending = chain == null ? null : chain.pendingLink();
        var open = CandidateGenerator.generate(view).stream()
                .filter(Candidate.PlaySpecial.class::isInstance)
                .map(Candidate.PlaySpecial.class::cast)
                .filter(s -> !refused.contains(s))
                .toList();
        if (pending == null) {
            return bestLink(view, open, SpecialAction.THREAD, true);
        }
        var current = view.events().stream()
                .filter(e -> e.eventId().equals(pending.eventId()))
                .findFirst();
        boolean matches = view.events().stream().anyMatch(EventView::openingMatch);
        if (current.isEmpty() || atRisk(current.get(), pending.outcomeId(), matches)) {
            var move = bestLink(view, open, SpecialAction.REWEAVE, matches);
            if (move != null
                    && move.target() instanceof Target.EventOutcome target
                    && !target.outcomeId().equals(pending.outcomeId())) {
                return move;
            }
        }
        return chain.confirmedLinks() < 2
                ? null
                : open.stream()
                        .filter(s -> s.action() == SpecialAction.TAPESTRY)
                        .findFirst()
                        .orElse(null);
    }

    private static boolean atRisk(EventView event, UUID outcome, boolean matches) {
        if (event.stalled() || matches && !event.openingMatch()) {
            return true;
        }
        int best = event.outcomes().stream()
                .mapToInt(OutcomeView::knownWeight)
                .max()
                .orElse(0);
        return event.outcomes().stream().noneMatch(o -> o.outcomeId().equals(outcome) && o.knownWeight() == best);
    }

    private static Candidate.PlaySpecial bestLink(
            EntitledObservation view, List<Candidate.PlaySpecial> open, SpecialAction action, boolean requireMatch) {
        var reading = BoardReading.of(view);
        return open.stream()
                .filter(s -> s.action() == action)
                .filter(s -> s.target() instanceof Target.EventOutcome target
                        && view.events().stream()
                                .anyMatch(e -> e.eventId().equals(target.eventId())
                                        && !e.stalled()
                                        && (!requireMatch || e.openingMatch())))
                .max(Comparator.comparingInt(s -> reading.rank(((Target.EventOutcome) s.target()).outcomeId())))
                .orElse(null);
    }

    static Candidate.PlayCard support(
            EntitledObservation view, Candidate.PlaySpecial special, Set<Candidate> refused, PolicyEntropy entropy) {
        var reading = BoardReading.of(view);
        var cards = FactionRecipePolicy.cardsById(view);
        var options = CandidateGenerator.generate(view).stream()
                .filter(Candidate.PlayCard.class::isInstance)
                .map(Candidate.PlayCard.class::cast)
                .toList();
        if (view.window().ref().round() == 2 && view.faction() != Faction.ERASERS) {
            var counters = options.stream()
                    .filter(c -> c.target() instanceof Target.Players targets && targets.special())
                    .filter(c -> !refused.contains(c))
                    .toList();
            if (!counters.isEmpty()) {
                return counters.get(entropy.nextIndex(counters.size()));
            }
        }
        var target = commitment(special);
        return options.stream()
                .filter(c -> !refused.contains(c))
                .filter(c -> supports(c, cards, target, reading))
                .max(Comparator.comparingInt(c -> strength(c, cards.get(c.cardInstanceId()), reading)))
                .orElse(null);
    }

    private static UUID commitment(Candidate.PlaySpecial special) {
        if (special != null && special.target() instanceof Target.Preview(var writing) && writing != null) {
            return writing.outcomeId();
        }
        if (special == null || !(special.target() instanceof Target.EventOutcome pair)) {
            return null;
        }
        return switch (special.action()) {
            case REWRITE, MIMIC, THREAD, REWEAVE, FORESIGHT, SEAL -> pair.outcomeId();
            default -> null;
        };
    }

    private static boolean supports(
            Candidate.PlayCard option, Map<UUID, DealtCard> cards, UUID target, BoardReading reading) {
        var type = cards.get(option.cardInstanceId()).type();
        var destination = switch (option.target()) {
            case Target.OutcomePair pair when type == CardType.SWING -> pair.targetOutcomeId();
            case Target.EventOutcome pair when type == CardType.PUSH -> pair.outcomeId();
            default -> null;
        };
        return destination != null && (target == null ? reading.isCommitment(destination) : destination.equals(target));
    }

    // Swing removes weight from a rival directly. Prefer the largest rival as the donor.
    private static int strength(Candidate.PlayCard choice, DealtCard card, BoardReading reading) {
        int direct =
                choice.target() instanceof Target.OutcomePair pair ? 101 + reading.rank(pair.sourceOutcomeId()) : 0;
        return card.grade().ordinal() * 202 + direct;
    }
}
