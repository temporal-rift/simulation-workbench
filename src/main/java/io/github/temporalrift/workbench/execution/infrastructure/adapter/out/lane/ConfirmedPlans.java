package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane;

import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.Board;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.shared.window.WindowKind;

/** Owned by one attempt. Only the acting seat's acknowledged commitments enter its next observation. */
final class ConfirmedPlans {
    private record Key(int seat, int era, int round) {}

    private final Map<Key, Board.OwnSubmission> accepted = new ConcurrentHashMap<>();

    void remember(EntitledObservation view, Candidate candidate) {
        if (!(candidate instanceof Candidate.RoundPlan plan) || plan.special() == null) {
            return;
        }
        var ref = view.window().ref();
        var special = plan.special();
        var target = special.target() instanceof Target.EventOutcome pair ? pair : null;
        var event = special.target() instanceof Target.Events events
                ? events.eventIds().getFirst()
                : target == null ? null : target.eventId();
        accepted.put(
                new Key(view.seatIndex(), ref.era(), ref.round()),
                new Board.OwnSubmission(
                        WindowKind.ACTION_ROUND,
                        ref.round(),
                        null,
                        null,
                        special.action(),
                        event,
                        target == null ? null : target.outcomeId(),
                        null,
                        null,
                        null));
    }

    EntitledObservation restore(EntitledObservation view) {
        var ref = view.window().ref();
        var own = new ArrayList<>(view.board().ownSubmissions());
        for (int round = 1; round <= 3 && (ref.round() == null || round < ref.round()); round++) {
            var choice = accepted.get(new Key(view.seatIndex(), ref.era(), round));
            if (choice != null && !own.contains(choice)) {
                own.add(choice);
            }
        }
        return own.size() == view.board().ownSubmissions().size()
                ? view
                : view.withBoard(view.board().withSubmissions(own));
    }
}
