package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.execution.infrastructure.serialization.ObservationJson;
import io.github.temporalrift.workbench.policy.PolicyFixtures;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.policy.domain.observation.DecisionWindow;
import io.github.temporalrift.workbench.policy.domain.observation.EntitledObservation;
import io.github.temporalrift.workbench.shared.game.Faction;
import io.github.temporalrift.workbench.shared.game.SpecialAction;

class ConfirmedPlansTest {
    @Test
    void onlyLaterRoundsOfThatSeatAndEraSeeTheConfirmedChoice() {
        var memory = new ConfirmedPlans();
        var target = new Target.EventOutcome(PolicyFixtures.EVENT_A, PolicyFixtures.A_LOW);
        var plan = new Candidate.RoundPlan(null, new Candidate.PlaySpecial(SpecialAction.REWRITE, target));
        memory.remember(view(0, 1, 1), plan);
        memory.remember(view(0, 1, 1), plan);
        var next = memory.restore(view(0, 1, 2));
        assertThat(next.board().ownSubmissions())
                .singleElement()
                .satisfies(s -> assertThat(s.outcomeId()).isEqualTo(target.outcomeId()));
        assertThat(ObservationJson.parse(ObservationJson.of(next))).isEqualTo(next);
        for (var other : List.of(view(0, 1, 1), view(1, 1, 2), view(0, 2, 2))) {
            assertThat(memory.restore(other).board().ownSubmissions()).isEmpty();
        }
    }

    @Test
    void combinedWritingRetainsPrivateCoordinatesWithoutInventingAnActiveWriting() {
        var memory = new ConfirmedPlans();
        var writing = new Target.EventOutcome(PolicyFixtures.EVENT_A, PolicyFixtures.A_HIGH);
        var plan = new Candidate.RoundPlan(
                null, new Candidate.PlaySpecial(SpecialAction.FORESIGHT, new Target.Preview(writing)));
        memory.remember(view(0, 1, 1), plan);
        var next = memory.restore(view(0, 1, 2));
        var entries = ObservationJson.parse(ObservationJson.of(next)).board().ownSubmissions();
        assertThat(entries).singleElement().satisfies(entry -> {
            assertThat(entry.eventId()).isEqualTo(writing.eventId());
            assertThat(entry.outcomeId()).isEqualTo(writing.outcomeId());
            assertThat(entry.writingReceipt()).isTrue();
        });
        assertThat(memory.restore(view(1, 1, 2)).board().ownSubmissions()).isEmpty();
    }

    private static EntitledObservation view(int seat, int era, int round) {
        return new EntitledObservation(
                seat,
                Faction.REVISIONISTS,
                PolicyFixtures.events(),
                PolicyFixtures.players(),
                new DecisionWindow.ActionRound(era, round, List.of(), List.of(), List.of()));
    }
}
