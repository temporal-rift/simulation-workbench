package io.github.temporalrift.workbench.experiment.domain.rules;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

import io.github.temporalrift.workbench.shared.rules.ParameterValue;

/**
 * One immutable version of the rules a variant may override: the parameters with their ranges and steps, the values
 * derived from them, the constraints the whole rules must satisfy, the properties held fixed, and the retired keys no
 * rules on this version may carry.
 */
public record ParameterSpace(
        int version,
        List<Parameter> parameters,
        List<Derived> derived,
        List<Constraint> constraints,
        List<HeldFixed> heldFixed,
        List<Retired> retired) {

    /** A space without retired keys. */
    public ParameterSpace(
            int version,
            List<Parameter> parameters,
            List<Derived> derived,
            List<Constraint> constraints,
            List<HeldFixed> heldFixed) {
        this(version, parameters, derived, constraints, heldFixed, List.of());
    }

    public ParameterSpace {
        if (version < 1) {
            throw new IllegalArgumentException("a parameter space version must be at least 1: " + version);
        }
        parameters = List.copyOf(parameters);
        derived = List.copyOf(derived);
        constraints = constraints.stream()
                .sorted(Comparator.comparing(Constraint::id))
                .toList();
        heldFixed = List.copyOf(heldFixed);
        retired = List.copyOf(retired);
        var keys = new HashSet<String>();
        for (var parameter : parameters) {
            requireUnique(keys, parameter.key());
        }
        for (var key : retired) {
            requireUnique(keys, key.key());
        }
        var numberKeys = parameters.stream()
                .filter(NumberParameter.class::isInstance)
                .map(Parameter::key)
                .collect(Collectors.toUnmodifiableSet());
        for (var value : derived) {
            requireUnique(keys, value.key());
            if (!numberKeys.contains(value.from())) {
                throw new IllegalArgumentException(
                        value.key() + " derives from " + value.from() + ", which is not a numeric parameter");
            }
        }
        var ids = new HashSet<String>();
        for (var constraint : constraints) {
            requireUnique(ids, constraint.id());
        }
    }

    private static void requireUnique(HashSet<String> seen, String name) {
        if (!seen.add(name)) {
            throw new IllegalArgumentException("a parameter space names " + name + " twice");
        }
    }

    public Optional<Parameter> parameter(String key) {
        return parameters.stream()
                .filter(parameter -> parameter.key().equals(key))
                .findFirst();
    }

    /** A property override may set: a number on a grid, a boolean, one of named values, or a list. */
    public sealed interface Parameter permits NumberParameter, BooleanParameter, ChoiceParameter, ListParameter {

        String key();

        /** The services that read it. */
        List<String> services();

        /** The value the shared configuration serves. */
        ParameterValue baselineValue();
    }

    /**
     * A numeric property.
     *
     * @param services the services that read it
     * @param baseline the value the shared configuration serves
     * @param step the grid the values lie on, starting from {@code min}
     */
    public record NumberParameter(
            String key, List<String> services, BigDecimal baseline, BigDecimal min, BigDecimal max, BigDecimal step)
            implements Parameter {

        public NumberParameter {
            Objects.requireNonNull(key, "key");
            services = requireServices(key, services);
            if (step.signum() <= 0 || min.compareTo(max) > 0) {
                throw new IllegalArgumentException(key + " has an empty range or a non-positive step");
            }
            if (!onGrid(baseline, min, max, step)) {
                throw new IllegalArgumentException(key + " has a baseline outside its range or off its step");
            }
        }

        /** Whether the value lies in {@code [min, max]} and on the step grid. */
        private static boolean onGrid(BigDecimal value, BigDecimal min, BigDecimal max, BigDecimal step) {
            return value.compareTo(min) >= 0
                    && value.compareTo(max) <= 0
                    && value.subtract(min).remainder(step).signum() == 0;
        }

        @Override
        public ParameterValue baselineValue() {
            return ParameterValue.of(baseline);
        }

        public boolean inRange(BigDecimal value) {
            return value.compareTo(min) >= 0 && value.compareTo(max) <= 0;
        }

        public boolean onStep(BigDecimal value) {
            return value.subtract(min).remainder(step).signum() == 0;
        }
    }

    /**
     * An on/off property: its only values are {@code true} and {@code false}.
     *
     * @param services the services that read it
     * @param baseline the value the shared configuration serves
     */
    public record BooleanParameter(String key, List<String> services, boolean baseline) implements Parameter {

        public BooleanParameter {
            Objects.requireNonNull(key, "key");
            services = requireServices(key, services);
        }

        @Override
        public ParameterValue baselineValue() {
            return ParameterValue.of(baseline);
        }
    }

    /**
     * A property whose value is one of a set of names.
     *
     * @param services the services that read it
     * @param baseline the value the shared configuration serves, one of {@code values}
     * @param values the names it may take, in the order a client lists them
     */
    public record ChoiceParameter(String key, List<String> services, String baseline, List<String> values)
            implements Parameter {

        public ChoiceParameter {
            Objects.requireNonNull(key, "key");
            services = requireServices(key, services);
            values = List.copyOf(values);
            if (values.size() < 2 || new HashSet<>(values).size() != values.size()) {
                throw new IllegalArgumentException(key + " must name at least two distinct values");
            }
            if (!values.contains(baseline)) {
                throw new IllegalArgumentException(key + " has a baseline that is not one of its values");
            }
        }

        @Override
        public ParameterValue baselineValue() {
            return new ParameterValue.Choice(baseline);
        }

        public boolean allows(String value) {
            return values.contains(value);
        }
    }

    /**
     * A property whose value is a list the rule allows, or, when the parameter is optional, absent.
     *
     * @param services the services that read it
     * @param baseline the value the shared configuration serves: a list, or {@link ParameterValue.Absent} when the
     *     parameter is optional and the configuration serves none
     * @param optional whether the property may be absent; an absent baseline document still satisfies the space
     */
    public record ListParameter(
            String key, List<String> services, ParameterValue baseline, boolean optional, ListRule rule)
            implements Parameter {

        public ListParameter {
            Objects.requireNonNull(key, "key");
            services = requireServices(key, services);
            Objects.requireNonNull(rule, "rule");
            if (!allows(baseline, optional, rule)) {
                throw new IllegalArgumentException(key + " has a baseline its rule does not allow");
            }
        }

        private static boolean allows(ParameterValue value, boolean optional, ListRule rule) {
            return switch (value) {
                case ParameterValue.Absent _ -> optional;
                case ParameterValue.Items items -> rule.allows(items);
                default -> false;
            };
        }

        @Override
        public ParameterValue baselineValue() {
            return baseline;
        }

        /** Whether the value is a list the rule allows, or absence for an optional parameter. */
        public boolean allows(ParameterValue value) {
            return allows(value, optional, rule);
        }
    }

    /** The lists a list parameter may take. */
    public sealed interface ListRule permits AllowedLists, NonIncreasingIntegers {

        boolean allows(ParameterValue.Items items);
    }

    /** Exactly one of the listed lists. */
    public record AllowedLists(List<ParameterValue.Items> lists) implements ListRule {

        public AllowedLists {
            lists = List.copyOf(lists);
            if (lists.isEmpty()) {
                throw new IllegalArgumentException("an allowed-lists rule must list at least one list");
            }
        }

        @Override
        public boolean allows(ParameterValue.Items items) {
            return lists.contains(items);
        }
    }

    /**
     * Whole numbers that never increase: {@code minLength} to {@code maxLength} of them, the first from
     * {@code firstMin} to {@code firstMax}, and every later one from {@code min} up to the one before it.
     */
    public record NonIncreasingIntegers(int minLength, int maxLength, int firstMin, int firstMax, int min)
            implements ListRule {

        public NonIncreasingIntegers {
            if (minLength < 1 || minLength > maxLength || firstMin > firstMax || min > firstMax) {
                throw new IllegalArgumentException("a non-increasing integers rule has an empty range");
            }
        }

        @Override
        public boolean allows(ParameterValue.Items items) {
            var values = items.items();
            if (values.size() < minLength || values.size() > maxLength) {
                return false;
            }
            BigDecimal previous = null;
            for (var value : values) {
                if (!(value instanceof ParameterValue.Decimal(var number)) || number.scale() > 0) {
                    return false;
                }
                var allowed = previous == null
                        ? number.compareTo(BigDecimal.valueOf(firstMin)) >= 0
                                && number.compareTo(BigDecimal.valueOf(firstMax)) <= 0
                        : number.compareTo(BigDecimal.valueOf(min)) >= 0 && number.compareTo(previous) <= 0;
                if (!allowed) {
                    return false;
                }
                previous = number;
            }
            return true;
        }
    }

    private static List<String> requireServices(String key, List<String> services) {
        var copy = List.copyOf(services);
        if (copy.isEmpty()) {
            throw new IllegalArgumentException(key + " is read by no service");
        }
        return copy;
    }

    /** A value that always equals {@code factor} times the parameter {@code from}. */
    public record Derived(String key, String from, BigDecimal factor) {}

    /** A condition on the whole effective rules, in the notation of {@link ConstraintExpression}. */
    public record Constraint(String id, ConstraintExpression expression, String description) {

        public static Constraint of(String id, String expression, String description) {
            return new Constraint(id, ConstraintExpression.parse(expression), description);
        }
    }

    /** A property no variant may change, and why. */
    public record HeldFixed(String key, String reason) {}

    /** A key an earlier version had and this one replaced: rules on this version must set the replacement instead. */
    public record Retired(String key, String replacement) {

        public Retired {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(replacement, "replacement");
        }
    }

    /** The retirement of a key, when this space retired it. */
    public Optional<Retired> retirement(String key) {
        return retired.stream().filter(entry -> entry.key().equals(key)).findFirst();
    }
}
