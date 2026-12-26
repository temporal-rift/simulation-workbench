package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.kafka;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.config.SaslConfigs;

/** Reopens the lane's login after every broker recycle. Credentials never enter the run description. */
final class LaneIdentity {
    private LaneIdentity() {}

    static void configure(Map<String, Object> properties, Path directory, String lane, UUID attempt) {
        if (!lane.matches("[a-z0-9][a-z0-9-]*")) {
            throw new IllegalArgumentException("Invalid Kafka lane identifier");
        }
        String identity = lane + "-observer";
        String login;
        try {
            login = Files.readString(directory.resolve(lane).resolve("login")).strip();
        } catch (IOException e) {
            throw new IllegalStateException("Missing Kafka observer credentials", e);
        }
        String prefix = "org.apache.kafka.common.security.plain.PlainLoginModule required username=\"" + identity
                + "\" password=\"";
        if (!login.startsWith(prefix) || !login.substring(prefix.length()).matches("[0-9a-f-]{36}\";")) {
            throw new IllegalStateException("Kafka observer identity does not match the lane");
        }
        String protocol = String.valueOf(properties.get(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG));
        if (!"SASL_PLAINTEXT".equals(protocol) && !"SASL_SSL".equals(protocol)) {
            throw new IllegalStateException("Kafka observers require SASL authentication");
        }
        properties.put(SaslConfigs.SASL_MECHANISM, "PLAIN");
        properties.put(SaslConfigs.SASL_JAAS_CONFIG, login);
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, identity + "." + attempt);
    }
}
