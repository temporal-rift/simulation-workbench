package io.github.temporalrift.workbench.execution.domain.run;

import java.util.List;

/**
 * Some variants lack a matching lane or their effective rules are unavailable ({@code MANIFEST_MISMATCH}).
 */
public class UnservedVariantsException extends RuntimeException {

    private final List<String> labels;

    public UnservedVariantsException(List<String> labels) {
        super("No matching lane or effective rules available for variants: " + String.join(", ", labels));
        this.labels = List.copyOf(labels);
    }

    public List<String> labels() {
        return labels;
    }
}
