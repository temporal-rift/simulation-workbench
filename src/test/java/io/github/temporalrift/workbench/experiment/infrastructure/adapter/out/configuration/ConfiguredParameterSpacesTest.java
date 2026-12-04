package io.github.temporalrift.workbench.experiment.infrastructure.adapter.out.configuration;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class ConfiguredParameterSpacesTest {

    @Test
    void aRetiredEntryIdentifiesItsMissingReplacement() {
        var document = new ObjectMapper().readTree("""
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
}
