package io.github.temporalrift.workbench.execution.infrastructure.adapter.out.kafka;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.MountableFile;

/** Disposable, separately trusted broker for one observer integration lane. */
final class ObserverBroker {
    private ObserverBroker() {}

    static void configure(KafkaContainer broker, Path root, String lane) throws IOException, InterruptedException {
        Path directory = Files.createDirectory(root.resolve(lane));
        String identity = lane + "-observer";
        String password = UUID.randomUUID().toString();
        String module = "org.apache.kafka.common.security.plain.PlainLoginModule required ";
        Files.writeString(
                directory.resolve("login"), module + "username=\"" + identity + "\" password=\"" + password + "\";");
        String storePassword = UUID.randomUUID().toString();
        keytool(
                directory,
                storePassword,
                "-genkeypair",
                "-keyalg",
                "EC",
                "-dname",
                "CN=localhost",
                "-ext",
                "SAN=DNS:localhost,IP:127.0.0.1",
                "-validity",
                "1");
        keytool(directory, storePassword, "-exportcert", "-rfc", "-file", "ca.pem");
        // Testcontainers names its mapped listener PLAINTEXT. Its protocol is set independently.
        broker.withCopyFileToContainer(MountableFile.forHostPath(directory.resolve("server.p12")), "/tmp/server.p12")
                .withEnv(
                        "KAFKA_LISTENER_SECURITY_PROTOCOL_MAP",
                        "BROKER:PLAINTEXT,PLAINTEXT:SASL_SSL,CONTROLLER:PLAINTEXT")
                .withEnv("KAFKA_SSL_KEYSTORE_TYPE", "PKCS12")
                .withEnv("KAFKA_SSL_KEYSTORE_LOCATION", "/tmp/server.p12")
                .withEnv("KAFKA_SSL_KEYSTORE_PASSWORD", storePassword)
                .withEnv("KAFKA_SSL_KEY_PASSWORD", storePassword)
                .withEnv("KAFKA_SASL_ENABLED_MECHANISMS", "PLAIN")
                .withEnv(
                        "KAFKA_LISTENER_NAME_PLAINTEXT_PLAIN_SASL_JAAS_CONFIG",
                        module + "user_" + identity + "=\"" + password + "\";");
    }

    private static void keytool(Path directory, String password, String... options)
            throws IOException, InterruptedException {
        String binary = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
        var builder = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", binary).toString(),
                "-keystore",
                "server.p12",
                "-storetype",
                "PKCS12",
                "-storepass:env",
                "STORE_PASSWORD",
                "-alias",
                "broker");
        builder.command().addAll(java.util.List.of(options));
        builder.directory(directory.toFile());
        builder.environment().put("STORE_PASSWORD", password);
        if (builder.inheritIO().start().waitFor() != 0) {
            throw new IOException("Cannot initialize the temporary Kafka certificate");
        }
    }
}
