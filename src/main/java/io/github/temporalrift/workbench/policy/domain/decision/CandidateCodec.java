package io.github.temporalrift.workbench.policy.domain.decision;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import io.github.temporalrift.workbench.policy.domain.observation.CardCategory;
import io.github.temporalrift.workbench.policy.domain.observation.DeclarationMode;
import io.github.temporalrift.workbench.shared.game.SpecialAction;

/**
 * The canonical text of a candidate. It is what the decision transcript retains, so a saved case can be
 * executed again from the transcript alone, and what the semantic digest hashes.
 */
public final class CandidateCodec {

    private static final String SEPARATOR = ":";
    private static final String LIST_SEPARATOR = ",";
    private static final String NO_TARGET = "-";
    private static final String PREVIEW = "preview";
    private static final String PLAN_PREFIX = "plan:";
    private static final int KEEP_ALL_FIELDS = -1;

    private CandidateCodec() {}

    public static String encode(Candidate candidate) {
        return switch (candidate) {
            case Candidate.KeepHand(var cardInstanceIds) -> "keep" + SEPARATOR + ids(cardInstanceIds);
            case Candidate.Declare(var mode, var eventId, var outcomeId) ->
                join("declare", mode.name(), eventId, outcomeId);
            case Candidate.Decline _ -> "decline";
            case Candidate.PlayCard(var cardInstanceId, var target) -> join("card", cardInstanceId, encode(target));
            case Candidate.PlaySpecial(var action, var target) -> join("special", action.name(), encode(target));
            case Candidate.RoundPlan(var card, var special) ->
                PLAN_PREFIX + (card == null ? NO_TARGET : encode(card)) + "|"
                        + (special == null ? NO_TARGET : encode(special));
            case Candidate.Pass _ -> "pass";
            case Candidate.PlayParadoxCard(var cardInstanceId, var target) ->
                join("paradox-card", cardInstanceId, encode(target));
            case Candidate.PassParadox _ -> "paradox-pass";
            case Candidate.ConfirmReady _ -> "ready";
        };
    }

    /**
     * @throws IllegalArgumentException when the text is not a candidate written by {@link #encode}
     */
    public static Candidate decode(String text) {
        var parts = text.split(SEPARATOR, 3);
        try {
            return switch (parts[0]) {
                case "keep" -> new Candidate.KeepHand(uuids(parts[1]));
                case "declare" -> declare(text);
                case "decline" -> new Candidate.Decline();
                case "card" -> new Candidate.PlayCard(UUID.fromString(parts[1]), decodeTarget(parts[2]));
                case "special" -> new Candidate.PlaySpecial(SpecialAction.valueOf(parts[1]), decodeTarget(parts[2]));
                case "plan" -> plan(text.substring(PLAN_PREFIX.length()));
                case "pass" -> new Candidate.Pass();
                case "paradox-card" ->
                    new Candidate.PlayParadoxCard(
                            UUID.fromString(parts[1]), (Target.EventOutcome) decodeTarget(parts[2]));
                case "paradox-pass" -> new Candidate.PassParadox();
                case "ready" -> new Candidate.ConfirmReady();
                default -> throw new IllegalArgumentException("Unknown candidate kind");
            };
        } catch (RuntimeException _) {
            throw new IllegalArgumentException("Not a retained candidate");
        }
    }

    private static Candidate.RoundPlan plan(String payload) {
        var slots = payload.split("\\|", KEEP_ALL_FIELDS);
        if (slots.length != 2
                || !(slots[0].startsWith("card:") || slots[0].equals(NO_TARGET))
                || !(slots[1].startsWith("special:") || slots[1].equals(NO_TARGET))) {
            throw new IllegalArgumentException("Invalid round plan slots");
        }
        var card = slots[0].equals(NO_TARGET) ? null : (Candidate.PlayCard) decode(slots[0]);
        var special = slots[1].equals(NO_TARGET) ? null : (Candidate.PlaySpecial) decode(slots[1]);
        var plan = new Candidate.RoundPlan(card, special);
        if (!encode(plan).equals(PLAN_PREFIX + payload)) {
            throw new IllegalArgumentException("Non-canonical round plan");
        }
        return plan;
    }

    private static Candidate declare(String text) {
        var parts = text.split(SEPARATOR, KEEP_ALL_FIELDS);
        return new Candidate.Declare(
                DeclarationMode.valueOf(parts[1]), UUID.fromString(parts[2]), UUID.fromString(parts[3]));
    }

    private static String encode(Target target) {
        return switch (target) {
            case null -> NO_TARGET;
            case Target.Preview(var writing) ->
                writing == null ? PREVIEW : join(PREVIEW, writing.eventId(), writing.outcomeId());
            case Target.Reservation(var event, var index) -> join("reserve", event, index);
            case Target.Disguise(var category) -> join("disguise", category.name());
            case Target.EventOutcome(var eventId, var outcomeId) -> join("outcome", eventId, outcomeId);
            case Target.OutcomePair(var eventId, var sourceOutcomeId, var targetOutcomeId) ->
                join("pair", eventId, sourceOutcomeId, targetOutcomeId);
            case Target.Events(var eventIds) -> "events" + SEPARATOR + ids(eventIds);
            case Target.Player(var playerId) -> join("player", playerId);
            case Target.Players(var playerIds, var special) ->
                (special ? "abilities" : "players") + SEPARATOR + ids(playerIds);
        };
    }

    private static Target decodeTarget(String text) {
        if (NO_TARGET.equals(text)) {
            return null;
        }
        var parts = text.split(SEPARATOR, KEEP_ALL_FIELDS);
        return switch (parts[0]) {
            case PREVIEW ->
                new Target.Preview(
                        parts.length == 1
                                ? null
                                : new Target.EventOutcome(UUID.fromString(parts[1]), UUID.fromString(parts[2])));
            case "reserve" -> new Target.Reservation(UUID.fromString(parts[1]), Integer.parseInt(parts[2]));
            case "disguise" -> new Target.Disguise(CardCategory.valueOf(parts[1]));
            case "outcome" -> new Target.EventOutcome(UUID.fromString(parts[1]), UUID.fromString(parts[2]));
            case "pair" ->
                new Target.OutcomePair(UUID.fromString(parts[1]), UUID.fromString(parts[2]), UUID.fromString(parts[3]));
            case "events" -> new Target.Events(uuids(parts[1]));
            case "player" -> new Target.Player(UUID.fromString(parts[1]));
            case "players" -> new Target.Players(uuids(parts[1]));
            case "abilities" -> new Target.Players(uuids(parts[1]), true);
            default -> throw new IllegalArgumentException("Unknown target kind");
        };
    }

    private static String join(Object... parts) {
        return String.join(SEPARATOR, Arrays.stream(parts).map(Object::toString).toList());
    }

    private static String ids(List<UUID> ids) {
        return String.join(LIST_SEPARATOR, ids.stream().map(UUID::toString).toList());
    }

    private static List<UUID> uuids(String text) {
        return text.isEmpty()
                ? List.of()
                : Arrays.stream(text.split(LIST_SEPARATOR))
                        .map(UUID::fromString)
                        .toList();
    }
}
