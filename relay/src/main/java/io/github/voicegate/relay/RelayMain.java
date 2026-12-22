package io.github.voicegate.relay;

import io.github.voicegate.core.Clock;
import io.github.voicegate.core.LinkCodes;
import io.github.voicegate.core.ResumeToken;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;

/** Starts the relay from environment variables. */
public final class RelayMain {
    private static final int MIN_SECRET_CHARS = 32;

    private RelayMain() { }

    public static void main(String[] args) {
        Map<String, String> env = System.getenv();
        int port = port(env.getOrDefault("PORT", "8080"));
        byte[] relaySecret = secret(env, "RELAY_SECRET");
        byte[] backendSecret = secret(env, "BACKEND_SECRET");
        // Every game server knows BACKEND_SECRET; with the same value it could also sign tokens for any player.
        if (Arrays.equals(relaySecret, backendSecret)) exit("RELAY_SECRET and BACKEND_SECRET must be different");
        Path webRoot = Path.of(env.getOrDefault("WEB_ROOT", "/app/web"));
        RelayServer.Brand brand = brand(env);
        Revocations revocations = revocations(Path.of(env.getOrDefault("DATA_DIR", "/app/data")));

        Hub hub = new Hub(new LinkCodes(Clock.SYSTEM, new SecureRandom()), new ResumeToken(relaySecret, Clock.SYSTEM), revocations, Clock.SYSTEM);
        RelayServer server = new RelayServer(port, hub, backendSecret, webRoot, brand);
        server.start();
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "voicegate-shutdown"));
    }

    private static int port(String value) {
        try {
            int port = Integer.parseInt(value.strip());
            if (port > 0 && port < 65536) return port;
        } catch (NumberFormatException ignored) {
            // Reported below.
        }
        return exit("PORT must be a number from 1 to 65535");
    }

    private static RelayServer.Brand brand(Map<String, String> env) {
        try {
            return RelayServer.Brand.fromEnv(env);
        } catch (IllegalArgumentException e) {
            return exit(e.getMessage());
        }
    }

    private static Revocations revocations(Path dataDir) {
        if (!Files.isDirectory(dataDir) || !Files.isWritable(dataDir)) {
            return exit("DATA_DIR " + dataDir + " must be a writable directory");
        }
        try {
            return new Revocations(dataDir.resolve("revoked.txt"), Clock.SYSTEM);
        } catch (IOException e) {
            return exit("Could not read " + dataDir.resolve("revoked.txt") + ": " + e);
        }
    }

    private static byte[] secret(Map<String, String> env, String name) {
        String value = env.get(name);
        if (value == null || value.length() < MIN_SECRET_CHARS) {
            return exit(name + " is required and must be at least " + MIN_SECRET_CHARS + " characters");
        }
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static <T> T exit(String message) {
        System.err.println(message);
        System.exit(1);
        throw new AssertionError();
    }
}
