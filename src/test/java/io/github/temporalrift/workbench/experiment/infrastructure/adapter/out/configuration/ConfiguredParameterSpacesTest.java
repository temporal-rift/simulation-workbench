package io.github.temporalrift.workbench.experiment.infrastructure.adapter.out.configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import io.github.temporalrift.workbench.experiment.domain.rules.ParameterSpace;
import io.github.temporalrift.workbench.shared.rules.ParameterValue;

class ConfiguredParameterSpacesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ParameterSpace spaceWith(String parameter) {
        return ConfiguredParameterSpaces.space(MAPPER.readTree("""
                {
                    "version": 5,
                    "parameters": [%s],
                    "derived": [],
                    "constraints": [],
                    "heldFixed": []
                }
                """.formatted(parameter)));
    }

    @Test
    void aRetiredEntryIdentifiesItsMissingReplacement() {
        var document = MAPPER.readTree("""
                {
                    "version": 4,
                    "parameters": [],
                    "derived": [],
                    "constraints": [],
                    "heldFixed": [],
                    "retired": [{"key": "game.rules.old"}]
                }
                """);

        assertThatThrownBy(() -> ConfiguredParameterSpaces.space(document))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("retired[0].replacement");
    }

    @Test
    void aChoiceIsReadWithItsValuesInOrder() {
        var space = spaceWith("""
                {"key": "game.rules.mode", "type": "CHOICE", "services": ["timeline-service"],
                 "baseline": "B", "values": ["B", "A"]}
                """);

        assertThat(space.parameter("game.rules.mode"))
                .contains(new ParameterSpace.ChoiceParameter(
                        "game.rules.mode", List.of("timeline-service"), "B", List.of("B", "A")));
    }

    @Test
    void anOptionalListIsReadWithAnAbsentBaselineAndItsAllowedLists() {
        var space = spaceWith("""
                {"key": "game.rules.group", "type": "LIST", "services": ["game-service"], "baseline": null,
                 "optional": true, "rule": {"kind": "ALLOWED_LISTS", "lists": [["X", "Y"]]}}
                """);

        var parameter = (ParameterSpace.ListParameter)
                space.parameter("game.rules.group").orElseThrow();
        assertThat(parameter.optional()).isTrue();
        assertThat(parameter.baselineValue()).isEqualTo(ParameterValue.Absent.INSTANCE);
        assertThat(parameter.rule()).isEqualTo(new ParameterSpace.AllowedLists(List.of((ParameterValue.Items)
                ParameterValue.of(MAPPER.readTree("[\"X\",\"Y\"]")))));
    }

    @Test
    void aListWithANonIncreasingRuleIsRead() {
        var space = spaceWith("""
                {"key": "game.rules.awards", "type": "LIST", "services": ["game-service"], "baseline": [2, 1],
                 "rule": {"kind": "NON_INCREASING_INTEGERS", "minLength": 1, "maxLength": 4, "firstMin": 1,
                          "firstMax": 4, "min": 0}}
                """);

        var parameter = (ParameterSpace.ListParameter)
                space.parameter("game.rules.awards").orElseThrow();
        assertThat(parameter.optional()).isFalse();
        assertThat(parameter.rule()).isEqualTo(new ParameterSpace.NonIncreasingIntegers(1, 4, 1, 4, 0));
    }

    @Test
    void aListBaselineItsRuleRefusesAndAnUnknownRuleAreRefused() {
        assertThatThrownBy(() -> spaceWith("""
                        {"key": "game.rules.awards", "type": "LIST", "services": ["game-service"], "baseline": [1, 2],
                         "rule": {"kind": "NON_INCREASING_INTEGERS", "minLength": 1, "maxLength": 4, "firstMin": 1,
                                  "firstMax": 4, "min": 0}}
                        """))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("game.rules.awards");
        assertThatThrownBy(() -> spaceWith("""
                        {"key": "game.rules.awards", "type": "LIST", "services": ["game-service"], "baseline": [1],
                         "rule": {"kind": "SORTED"}}
                        """))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SORTED");
        assertThatThrownBy(() -> spaceWith("""
                        {"key": "game.rules.group", "type": "LIST", "services": ["game-service"], "baseline": null,
                         "rule": {"kind": "ALLOWED_LISTS", "lists": [["X", "Y"]]}}
                        """))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("game.rules.group");
    }

    @Test
    void aChoiceWhoseBaselineIsNotOneOfItsValuesIsRefused() {
        assertThatThrownBy(() -> spaceWith("""
                        {"key": "game.rules.mode", "type": "CHOICE", "services": ["timeline-service"],
                         "baseline": "C", "values": ["A", "B"]}
                        """))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("game.rules.mode");
    }
}
