package io.github.temporalrift.workbench.shared.rules;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

import io.github.temporalrift.workbench.shared.text.JsonText;

/**
 * The value of one overridable rule property: a number for a numeric parameter, a flag for a boolean one, a named
 * value for a choice, a list of numbers or names for a list, or absence for an optional list. Numbers compare by
 * value, so {@code 25} and {@code 25.0} are one value, also inside a list.
 */
public sealed interface ParameterValue {

    /** A numeric value, without trailing zeros. */
    record Decimal(BigDecimal value) implements ParameterValue {

        public Decimal {
            value = normalized(value);
        }

        @Override
        public String text() {
            return value.toPlainString();
        }

        @Override
        public String toString() {
            return text();
        }

        @Override
        public JsonNode json() {
            return value.scale() == 0 && value.precision() <= 18
                    ? JsonNodeFactory.instance.numberNode(value.longValueExact())
                    : JsonNodeFactory.instance.numberNode(value);
        }
    }

    /** A boolean value. */
    record Flag(boolean value) implements ParameterValue {

        @Override
        public String text() {
            return Boolean.toString(value);
        }

        @Override
        public String toString() {
            return text();
        }

        @Override
        public JsonNode json() {
            return JsonNodeFactory.instance.booleanNode(value);
        }
    }

    /** One named value of a choice. */
    record Choice(String value) implements ParameterValue {

        public Choice {
            Objects.requireNonNull(value, "value");
        }

        /** The value as JSON text, so that it never reads back as a number or a flag. */
        @Override
        public String text() {
            return json().toString();
        }

        @Override
        public String toString() {
            return value;
        }

        @Override
        public JsonNode json() {
            return JsonNodeFactory.instance.stringNode(value);
        }
    }

    /** A list of numbers and names, in order. */
    record Items(List<ParameterValue> items) implements ParameterValue {

        public Items {
            items = List.copyOf(items);
            for (var item : items) {
                if (!(item instanceof Decimal) && !(item instanceof Choice)) {
                    throw new IllegalArgumentException("a list item must be a number or a string: " + item);
                }
            }
        }

        /** The list as JSON text. */
        @Override
        public String text() {
            return json().toString();
        }

        @Override
        public String toString() {
            return items.stream().map(ParameterValue::toString).collect(Collectors.joining(", ", "[", "]"));
        }

        @Override
        public JsonNode json() {
            var array = JsonNodeFactory.instance.arrayNode();
            items.forEach(item -> array.add(item.json()));
            return array;
        }
    }

    /** The absence of an optional property: an override with it removes the property from the rules. */
    enum Absent implements ParameterValue {
        INSTANCE;

        @Override
        public String text() {
            return "null";
        }

        @Override
        public String toString() {
            return text();
        }

        @Override
        public JsonNode json() {
            return JsonNodeFactory.instance.nullNode();
        }
    }

    static ParameterValue of(BigDecimal value) {
        return new Decimal(value);
    }

    static ParameterValue of(boolean value) {
        return new Flag(value);
    }

    /**
     * The value a JSON number, boolean, string, array of numbers and strings, or {@code null} stands for.
     *
     * @throws IllegalArgumentException for any other JSON value
     */
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    static ParameterValue of(JsonNode json) {
        if (json.isNull()) {
            return Absent.INSTANCE;
        }
        if (json.isArray()) {
            return new Items(json.valueStream().map(ParameterValue::item).toList());
        }
        return item(json, true);
    }

    private static ParameterValue item(JsonNode json) {
        return item(json, false);
    }

    private static ParameterValue item(JsonNode json, boolean flagAllowed) {
        if (json.isNumber()) {
            return new Decimal(json.decimalValue());
        }
        if (json.isString()) {
            return new Choice(json.asString());
        }
        if (flagAllowed && json.isBoolean()) {
            return new Flag(json.asBoolean());
        }
        throw new IllegalArgumentException(
                "a parameter value must be a number, a boolean, a string, a list of numbers and strings, or null: "
                        + json);
    }

    /** The value {@link #text()} wrote. */
    static ParameterValue parse(String text) {
        return switch (text) {
            case "true" -> new Flag(true);
            case "false" -> new Flag(false);
            default ->
                text.startsWith("\"") || text.startsWith("[") || text.equals("null")
                        ? of(JsonText.readTree(text, "parameter value " + text))
                        : new Decimal(new BigDecimal(text));
        };
    }

    /**
     * The value as stored in text: a plain decimal, {@code true} or {@code false}, and JSON text for a choice, a list
     * or absence, so every form reads back unambiguously.
     */
    String text();

    /** The value as the JSON a rules document and a manifest carry, and as it is serialised. */
    @JsonValue
    JsonNode json();

    /** The value without trailing zeros, so that {@code 25}, {@code 25.0} and {@code 2.5E+1} are one value. */
    static BigDecimal normalized(BigDecimal value) {
        var stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }
}
