package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.UUID;

import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.CardCategory;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.ForesightMode;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.ForesightReservation;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.RoundPlanCard;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.RoundPlanSpecial;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.RoundSlotTarget;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.SpecialAction;
import io.github.temporalrift.workbench.execution.infrastructure.adapter.out.lane.action.model.SubmitRoundPlanRequest;
import io.github.temporalrift.workbench.policy.domain.decision.Candidate;
import io.github.temporalrift.workbench.policy.domain.decision.CandidateCodec;
import io.github.temporalrift.workbench.policy.domain.decision.Target;

/** Builds one participant command. Identical retries address the same plan within this game and seat. */
final class RoundPlanRequestMapper {
    private RoundPlanRequestMapper() {}

    static SubmitRoundPlanRequest request(UUID game, UUID player, int era, int round, Candidate.RoundPlan plan) {
        var key = game + "/" + player + "/" + era + "/" + round + "/" + CandidateCodec.encode(plan);
        var request = new SubmitRoundPlanRequest(UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)));
        if (plan.card() != null) {
            request.card(card(plan.card()));
        }
        if (plan.special() != null) {
            request.special(special(plan.special()));
        }
        return request;
    }

    private static RoundPlanCard card(Candidate.PlayCard choice) {
        // The generated client defaults both optional lists to empty. Present lists require at least one target.
        var card =
                new RoundPlanCard(choice.cardInstanceId()).targetEventIds(null).nullifyTargets(null);
        return switch (choice.target()) {
            case Target.EventOutcome(var event, var outcome) ->
                card.targetEventId(event).targetOutcomeId(outcome);
            case Target.OutcomePair(var event, var source, var outcome) ->
                card.targetEventId(event).sourceOutcomeId(source).targetOutcomeId(outcome);
            case Target.Player(var player) -> card.targetPlayerId(player);
            case Target.Events(var events) -> card.targetEventIds(new LinkedHashSet<>(events));
            case Target.Preview _, Target.Reservation _ ->
                throw new IllegalArgumentException("Forecast belongs to the ability slot");
            case Target.Disguise(var category) -> card.disguiseCategory(CardCategory.valueOf(category.name()));
            case Target.Players(var players, var special) ->
                card.nullifyTargets(players.stream()
                        .map(id -> new RoundSlotTarget(
                                id, special ? RoundSlotTarget.SlotEnum.SPECIAL : RoundSlotTarget.SlotEnum.CARD))
                        .toList());
        };
    }

    private static RoundPlanSpecial special(Candidate.PlaySpecial choice) {
        var action = SpecialAction.valueOf(choice.action().name());
        var special = new RoundPlanSpecial(action);
        if (action == SpecialAction.FORESIGHT) {
            special.foresightMode(ForesightMode.WRITE);
        }
        return switch (choice.target()) {
            case null -> special;
            case Target.Preview(var writing) ->
                writing == null
                        ? special.foresightMode(ForesightMode.PREVIEW_ONLY)
                        : special.foresightMode(ForesightMode.WRITE_AND_PREVIEW)
                                .targetEventId(writing.eventId())
                                .targetOutcomeId(writing.outcomeId());
            case Target.Reservation(var event, var index) ->
                special.foresightMode(ForesightMode.RESERVE).reservation(new ForesightReservation(event, index));
            case Target.Player(var player) -> special.targetPlayerId(player);
            case Target.Events(var events) when events.size() == 1 -> special.targetEventId(events.getFirst());
            case Target.EventOutcome(var event, var outcome) ->
                special.targetEventId(event).targetOutcomeId(outcome);
            default -> throw new IllegalArgumentException("Invalid faction slot target");
        };
    }
}
