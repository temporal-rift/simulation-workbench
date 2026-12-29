package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.ForesightMode;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.RoundSlotTarget;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.Target;
import io.github.temporalrift.workbench.shared.game.SpecialAction;

class RoundPlanRequestMapperTest {
    private final UUID game = UUID.randomUUID();
    private final UUID player = UUID.randomUUID();
    private final UUID event = UUID.randomUUID();
    private final UUID outcome = UUID.randomUUID();

    @Test
    void scopesRetriesToSeatGameWindowAndBothChoices() {
        var empty = new Candidate.RoundPlan(null, null);
        var plan = new Candidate.RoundPlan(null, new Candidate.PlaySpecial(SpecialAction.TAPESTRY, null));
        var request = RoundPlanRequestMapper.request(game, player, 1, 1, plan);
        assertThat(request.getCard()).isNull();
        assertThat(request.getSpecial().getTargetEventId()).isNull();
        assertThat(request.getPlanId())
                .isEqualTo(
                        RoundPlanRequestMapper.request(game, player, 1, 1, plan).getPlanId())
                .isNotIn(
                        RoundPlanRequestMapper.request(UUID.randomUUID(), player, 1, 1, plan)
                                .getPlanId(),
                        RoundPlanRequestMapper.request(game, UUID.randomUUID(), 1, 1, plan)
                                .getPlanId(),
                        RoundPlanRequestMapper.request(game, player, 2, 1, plan).getPlanId(),
                        RoundPlanRequestMapper.request(game, player, 1, 2, plan).getPlanId(),
                        RoundPlanRequestMapper.request(game, player, 1, 1, empty)
                                .getPlanId());
    }

    @Test
    void scanOmitsNullifyTargetsAndPreservesTheEventSet() {
        var plan = new Candidate.RoundPlan(
                new Candidate.PlayCard(UUID.randomUUID(), new Target.Events(List.of(event))), null);
        var card = RoundPlanRequestMapper.request(game, player, 1, 1, plan).getCard();
        assertThat(card.getTargetEventIds()).containsExactly(event);
        assertThat(card.getNullifyTargets()).isNull();
    }

    @Test
    void targetsCardSlotsWithoutReadingOpponentPlansAndWritesTheSelectedOutcome() {
        var opponents = List.of(UUID.randomUUID(), UUID.randomUUID());
        var plan = new Candidate.RoundPlan(
                new Candidate.PlayCard(UUID.randomUUID(), new Target.Players(opponents)),
                new Candidate.PlaySpecial(SpecialAction.FORESIGHT, new Target.EventOutcome(event, outcome)));
        var request = RoundPlanRequestMapper.request(game, player, 1, 1, plan);
        assertThat(request.getCard().getNullifyTargets())
                .containsExactlyElementsOf(opponents.stream()
                        .map(id -> new RoundSlotTarget(id, RoundSlotTarget.SlotEnum.CARD))
                        .toList());
        assertThat(request.getCard().getTargetEventIds()).isNull();
        assertThat(request.getSpecial().getForesightMode()).isEqualTo(ForesightMode.WRITE);
        assertThat(request.getSpecial().getTargetOutcomeId()).isEqualTo(outcome);
    }

    @Test
    void sendsOnlyTheEventForFulfillmentAndPreservesBothEndsOfASwing() {
        var source = UUID.randomUUID();
        var plan = new Candidate.RoundPlan(
                new Candidate.PlayCard(UUID.randomUUID(), new Target.OutcomePair(event, source, outcome)),
                new Candidate.PlaySpecial(SpecialAction.FULFILLMENT, new Target.Events(List.of(event))));
        var request = RoundPlanRequestMapper.request(game, player, 1, 2, plan);
        assertThat(request.getCard().getSourceOutcomeId()).isEqualTo(source);
        assertThat(request.getCard().getTargetEventIds()).isNull();
        assertThat(request.getCard().getNullifyTargets()).isNull();
        assertThat(request.getCard().getTargetOutcomeId()).isEqualTo(outcome);
        assertThat(request.getSpecial().getTargetEventId()).isEqualTo(event);
        assertThat(request.getSpecial().getTargetOutcomeId()).isNull();
    }
}
