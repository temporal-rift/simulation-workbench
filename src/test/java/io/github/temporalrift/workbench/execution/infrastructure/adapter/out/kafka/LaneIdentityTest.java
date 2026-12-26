package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LaneIdentityTest {
    @TempDir
    Path directory;

    private final Map<String, Object> properties = new HashMap<>();
    private final UUID attempt = UUID.randomUUID();

    @Test
    void refreshesOnlyTheAssignedObserverAfterRecycle() throws IOException {
        var path = Files.createDirectory(directory.resolve("lane-a")).resolve("login");
        properties.put("security.protocol", "SASL_SSL");
        for (int generation = 0; generation < 2; generation++) {
            String login = login("lane-a");
            Files.writeString(path, login);
            configure();
            assertThat(properties)
                    .containsEntry("group.id", "lane-a-observer." + attempt)
                    .containsEntry("security.protocol", "SASL_SSL")
                    .containsEntry("sasl.jaas.config", login);
        }
    }

    @Test
    void acceptsTheLocalBrokerLoginButRejectsAppendedJaasOptions() throws IOException {
        var path = Files.createDirectory(directory.resolve("lane-a")).resolve("login");
        properties.put("security.protocol", "SASL_PLAINTEXT");
        String login = login("lane-a");
        Files.writeString(path, login + "\n");
        configure();
        assertThat(properties)
                .containsEntry("sasl.mechanism", "PLAIN")
                .containsEntry("security.protocol", "SASL_PLAINTEXT")
                .containsEntry("group.id", "lane-a-observer." + attempt);

        Files.writeString(path, login + " extra;");
        assertThatThrownBy(this::configure)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Kafka observer identity does not match the lane");
    }

    @Test
    void rejectsMissingCrossLaneAndUnauthenticatedSettings() throws IOException {
        properties.put("security.protocol", "SASL_PLAINTEXT");
        assertThatThrownBy(this::configure).isInstanceOf(IllegalStateException.class);
        var path = Files.createDirectory(directory.resolve("lane-a")).resolve("login");
        Files.writeString(path, login("lane-b"));
        assertThatThrownBy(this::configure).isInstanceOf(IllegalStateException.class);
        Files.writeString(path, login("lane-a"));
        properties.put("security.protocol", "PLAINTEXT");
        assertThatThrownBy(this::configure).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> LaneIdentity.configure(properties, directory, "../lane-a", attempt))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(properties).doesNotContainKey("sasl.jaas.config");
    }

    private void configure() {
        LaneIdentity.configure(properties, directory, "lane-a", attempt);
    }

    private static String login(String lane) {
        return "org.apache.kafka.common.security.plain.PlainLoginModule required username=\"" + lane
                + "-observer\" password=\"" + UUID.randomUUID() + "\";";
    }
}
