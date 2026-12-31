package io.github.voicegate.relay;

import io.github.voicegate.core.Clock;
import io.github.voicegate.core.LinkCodes;
import io.github.voicegate.core.ResumeToken;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import java.util.function.Supplier;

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
        Path home = home();
        Path webRoot = path(env, "WEB_ROOT", home.resolve("web"));
        if (!Files.isRegularFile(webRoot.resolve("index.html"))) exit("WEB_ROOT " + webRoot + " does not hold the voice page");
        Path dataDir = path(env, "DATA_DIR", home.resolve("data"));
        RelayServer.Brand brand = checked(() -> RelayServer.Brand.fromEnv(env));
        RelayServer.Limits limits = checked(() -> RelayServer.Limits.fromEnv(env));
        Revocations revocations = revocations(dataDir);

        Hub hub = new Hub(new LinkCodes(Clock.SYSTEM, new SecureRandom()), new ResumeToken(relaySecret, Clock.SYSTEM), revocations, Clock.SYSTEM);
        RelayServer server = new RelayServer(port, hub, backendSecret, webRoot, dataDir.resolve("page"), brand, limits);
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

    /** The folder the relay is installed in: its jar is in {@code lib/}, next to {@code web/}. */
    private static Path home() {
        try {
            return Path.of(RelayMain.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent().getParent();
        } catch (URISyntaxException e) {
            return Path.of("").toAbsolutePath();
        }
    }

    private static Path path(Map<String, String> env, String name, Path fallback) {
        String value = env.get(name);
        return value == null || value.isBlank() ? fallback : Path.of(value.strip());
    }

    private static <T> T checked(Supplier<T> setting) {
        try {
            return setting.get();
        } catch (IllegalArgumentException e) {
            return exit(e.getMessage());
        }
    }

    private static Revocations revocations(Path dataDir) {
        try {
            Files.createDirectories(dataDir);
        } catch (IOException ignored) {
            // Reported below.
        }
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
