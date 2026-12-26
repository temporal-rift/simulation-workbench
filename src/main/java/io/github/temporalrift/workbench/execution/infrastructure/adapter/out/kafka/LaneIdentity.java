package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.kafka;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.config.SaslConfigs;
import org.apache.kafka.common.config.SslConfigs;
import org.apache.kafka.common.security.plain.PlainLoginModule;

/** Reopens the lane's login after every broker recycle. Credentials never enter the run description. */
final class LaneIdentity {
    private static final Pattern LANE = Pattern.compile("[a-z0-9][a-z0-9-]*");
    private static final Pattern PASSWORD = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\";");

    private LaneIdentity() {}

    static void configure(Map<String, Object> properties, Path directory, String lane, UUID attempt) {
        Objects.requireNonNull(attempt, "Kafka observer attempt is required");
        if (lane == null || !LANE.matcher(lane).matches()) {
            throw new IllegalArgumentException("Invalid Kafka lane identifier");
        }
        if (!"SASL_SSL".equals(String.valueOf(properties.get(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG)))) {
            throw new IllegalStateException("Kafka observers require SASL_SSL");
        }
        String identity = lane + "-observer";
        Path root = directory.resolve(lane);
        String login = readLogin(root.resolve("login"), identity);
        properties.put(SslConfigs.SSL_ENDPOINT_IDENTIFICATION_ALGORITHM_CONFIG, "https");
        properties.put(SslConfigs.SSL_TRUSTSTORE_TYPE_CONFIG, "PEM");
        properties.put(
                SslConfigs.SSL_TRUSTSTORE_LOCATION_CONFIG,
                root.resolve("ca.pem").toString());
        properties.put(SaslConfigs.SASL_MECHANISM, "PLAIN");
        properties.put(SaslConfigs.SASL_JAAS_CONFIG, login);
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, identity + "." + attempt);
    }

    private static String readLogin(Path file, String identity) {
        String login;
        try {
            login = Files.readString(file).strip();
        } catch (IOException e) {
            throw new IllegalStateException("Missing Kafka observer credentials", e);
        }
        String prefix = PlainLoginModule.class.getName() + " required username=\"" + identity + "\" password=\"";
        if (!login.startsWith(prefix)) {
            throw new IllegalStateException("Kafka observer identity does not match the lane");
        }
        if (!PASSWORD.matcher(login.substring(prefix.length())).matches()) {
            throw new IllegalStateException("Malformed Kafka observer password");
        }
        return login;
    }
}
