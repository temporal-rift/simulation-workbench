package io.github.temporalrift.workbench.shared.infrastructure.config;

import java.util.LinkedHashSet;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.module.SimpleModule;

import io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.OverrideValues;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.ListParameterDefinition;
import io.github.temporalrift.workbench.shared.infrastructure.adapter.in.rest.v1.model.OverrideValue;

@Configuration
class JacksonConfig {

    /**
     * The generated models read unique arrays as sets. Their default hash order would reorder what a designer
     * typed, and for enums would differ between runs, so a manifest's seeds and faction sets keep their order.
     */
    @Bean
    JsonMapperBuilderCustomizer uniqueArraysKeepTheirOrder() {
        return builder -> builder.addModule(new SimpleModule().addAbstractTypeMapping(Set.class, LinkedHashSet.class));
    }

    /** An override value is read as the JSON it is; the generated union names none of its types. */
    @Bean
    JsonMapperBuilderCustomizer overrideValuesKeepTheirJson() {
        return builder -> builder.addModule(
                new SimpleModule().addAbstractTypeMapping(OverrideValue.class, OverrideValues.Value.class));
    }
    /** The contract requires an explicit null baseline when an optional list is absent. */
    @Bean
    JsonMapperBuilderCustomizer listParametersKeepTheirNullBaseline() {
        return builder -> builder.addMixIn(ListParameterDefinition.class, ListParameterBaseline.class);
    }

    private abstract static class ListParameterBaseline {

        @JsonInclude(JsonInclude.Include.ALWAYS)
        abstract Object getBaseline();
    }
}
