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
        var path = Files.createDirectory(directory.resolve("lane-a")).resolve("password");
        properties.put("security.protocol", "SASL_SSL");
        for (int generation = 0; generation < 2; generation++) {
            String password = UUID.randomUUID().toString();
            Files.writeString(path, password);
            configure();
            assertThat(properties)
                    .containsEntry("group.id", "lane-a-observer." + attempt)
                    .containsEntry("security.protocol", "SASL_SSL")
                    .containsEntry("sasl.jaas.config", login(password));
        }
    }

    @Test
    void rejectsSaslPlaintextBeforeReadingCredentials() {
        properties.put("security.protocol", "SASL_PLAINTEXT");
        assertThatThrownBy(this::configure)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Kafka observers require SASL_SSL")
                .hasNoCause();
        assertThat(properties).containsOnlyKeys("security.protocol");
    }

    @Test
    void rejectsMissingAttemptBeforeReadingCredentials() {
        properties.put("security.protocol", "SASL_SSL");
        assertThatThrownBy(() -> LaneIdentity.configure(properties, directory, "lane-a", null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("Kafka observer attempt is required");
        assertThat(properties).doesNotContainKey("group.id");
    }

    @Test
    void requiresHostnameVerificationAndAnExactPasswordFormat() throws IOException {
        var path = Files.createDirectory(directory.resolve("lane-a")).resolve("password");
        properties.put("security.protocol", "SASL_SSL");
        String login = UUID.randomUUID().toString();
        Files.writeString(path, login + "\n");
        configure();
        assertThat(properties)
                .containsEntry("sasl.mechanism", "PLAIN")
                .containsEntry("security.protocol", "SASL_SSL")
                .containsEntry("ssl.endpoint.identification.algorithm", "https")
                .containsEntry(
                        "ssl.truststore.location", path.resolveSibling("ca.pem").toString())
                .containsEntry("group.id", "lane-a-observer." + attempt);

        for (String invalid : java.util.List.of(login + " extra;", login.replaceAll("[0-9a-f-]{36}", "a".repeat(36)))) {
            Files.writeString(path, invalid);
            assertThatThrownBy(this::configure)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("Malformed Kafka observer password");
        }
    }

    @Test
    void rejectsMissingCredentialsJaasInjectionAndUnauthenticatedSettings() throws IOException {
        properties.put("security.protocol", "SASL_SSL");
        assertThatThrownBy(this::configure).isInstanceOf(IllegalStateException.class);
        var path = Files.createDirectory(directory.resolve("lane-a")).resolve("password");
        Files.writeString(path, login(UUID.randomUUID().toString()).replace("lane-a", "lane-b"));
        assertThatThrownBy(this::configure)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Malformed Kafka observer password");
        Files.writeString(path, UUID.randomUUID().toString());
        properties.put("security.protocol", "PLAINTEXT");
        assertThatThrownBy(this::configure).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> LaneIdentity.configure(properties, directory, "../lane-a", attempt))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(properties).doesNotContainKey("sasl.jaas.config");
    }

    private void configure() {
        LaneIdentity.configure(properties, directory, "lane-a", attempt);
    }

    private static String login(String password) {
        return "org.apache.kafka.common.security.plain.PlainLoginModule required "
                + "username=\"lane-a-observer\" password=\"" + password + "\";";
    }
}
