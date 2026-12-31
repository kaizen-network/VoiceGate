package io.github.voicegate.paper;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.voicegate.core.Clock;
import io.github.voicegate.core.LinkCodes;
import io.github.voicegate.core.ResumeToken;
import io.github.voicegate.relay.Hub;
import io.github.voicegate.relay.RelayServer;
import io.github.voicegate.relay.Revocations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class RelayClientTest {
    private static final String SECRET = "test-backend-secret-0123456789abcdef";
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final long CAP = 150;
    private static final long[] BACKOFF = {10, 20, 40, 80, CAP};

    @TempDir
    Path web;
    private final ResumeToken tokens = new ResumeToken(new byte[32], Clock.SYSTEM);
    private final HttpClient http = HttpClient.newHttpClient();
    private final List<RelayClient> clients = new ArrayList<>();
    private RelayServer relay;

    @AfterEach
    void stop() {
        clients.forEach(RelayClient::close);
        if (relay != null) relay.stop();
    }

    private void startRelay(int port) throws Exception {
        Files.writeString(web.resolve("index.html"), "<p>voice page</p>");
        Hub hub = new Hub(new LinkCodes(Clock.SYSTEM, new Random(7)), tokens, new Revocations(web.resolve("revoked.txt"), Clock.SYSTEM), Clock.SYSTEM);
        relay = new RelayServer(port, hub, SECRET.getBytes(StandardCharsets.UTF_8), web, web.resolve("page"),
                RelayServer.Brand.fromEnv(Map.of()), RelayServer.Limits.fromEnv(Map.of()));
        relay.start();
    }

    /** Collects the warnings a client logs. */
    private static final class Warnings extends Handler {
        final List<String> messages = new CopyOnWriteArrayList<>();
        final Logger logger;

        Warnings(String name) {
            logger = Logger.getLogger("voicegate-test-" + name);
            logger.setUseParentHandlers(false);
            logger.addHandler(this);
        }

        long count(String part) {
            return messages.stream().filter(m -> m.contains(part)).count();
        }

        @Override public void publish(LogRecord record) {
            if (record.getLevel().intValue() >= Level.WARNING.intValue()) messages.add(record.getMessage());
        }

        @Override public void flush() { }

        @Override public void close() { }
    }

    private RelayClient client(Logger log, String secret, Runnable onWelcome) {
        return client(log, secret, onWelcome, relay.port(), 15_000);
    }

    private RelayClient client(Logger log, String secret, Runnable onWelcome, int port, long silentLimit) {
        URI url = URI.create("ws://localhost:" + port + "/backend");
        RelayClient client = new RelayClient(log, url, "survival", secret, msg -> { }, frame -> { }, onWelcome, BACKOFF, silentLimit);
        clients.add(client);
        return client;
    }

    /** Passes connections on to the relay; those open when {@code cut} rises stay open but carry nothing more. */
    private void forward(ServerSocket from, AtomicInteger cut) {
        background(() -> {
            while (true) {
                Socket in = from.accept();
                Socket out = new Socket("localhost", relay.port());
                int mine = cut.get();
                background(() -> copy(in, out, () -> cut.get() == mine));
                background(() -> copy(out, in, () -> cut.get() == mine));
            }
        });
    }

    private static void copy(Socket from, Socket to, BooleanSupplier open) throws IOException {
        byte[] buffer = new byte[4096];
        for (int n; (n = from.getInputStream().read(buffer)) > 0; ) {
            if (open.getAsBoolean()) to.getOutputStream().write(buffer, 0, n);
        }
    }

    private interface IoTask {
        void run() throws IOException;
    }

    private static void background(IoTask task) {
        Thread.startVirtualThread(() -> {
            try {
                task.run();
            } catch (IOException ended) {
                // The test is over.
            }
        });
    }

    private static JsonObject roster() {
        JsonObject steve = new JsonObject();
        steve.addProperty("uuid", STEVE.toString());
        steve.addProperty("name", "Steve");
        steve.addProperty("state", "ready");
        JsonArray players = new JsonArray();
        players.add(steve);
        JsonObject msg = new JsonObject();
        msg.addProperty("t", "roster");
        msg.add("players", players);
        return msg;
    }

    /** A browser resuming as Steve; it sees status ready only once the relay has the backend's roster. */
    private void awaitSteveReady() throws Exception {
        BlockingQueue<JsonObject> texts = new LinkedBlockingQueue<>();
        WebSocket ws = http.newWebSocketBuilder().buildAsync(URI.create("ws://localhost:" + relay.port() + "/ws"), new WebSocket.Listener() {
            private final StringBuilder text = new StringBuilder();

            @Override public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                text.append(data);
                if (last) {
                    texts.add(JsonParser.parseString(text.toString()).getAsJsonObject());
                    text.setLength(0);
                }
                webSocket.request(1);
                return null;
            }
        }).get(5, TimeUnit.SECONDS);
        ws.sendText("{\"t\":\"hello\",\"v\":1,\"lang\":\"en\",\"token\":\"" + tokens.issue(STEVE) + "\"}", true);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        try {
            while (System.nanoTime() < deadline) {
                JsonObject msg = texts.poll(100, TimeUnit.MILLISECONDS);
                if (msg != null && "status".equals(msg.get("t").getAsString()) && "ready".equals(msg.get("state").getAsString())) {
                    assertEquals("survival", msg.get("server").getAsString());
                    return;
                }
            }
            fail("browser never saw Steve ready");
        } finally {
            ws.abort();
        }
    }

    /** Waits until {@code attempts} reaches {@code target} and returns when that happened, in nanos. */
    private static long awaitAttempts(IntSupplier attempts, int target) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (attempts.getAsInt() < target) {
            if (System.nanoTime() > deadline) fail("only " + attempts.getAsInt() + " attempts, expected " + target);
            Thread.sleep(2);
        }
        return System.nanoTime();
    }

    @Test
    void sendsRosterAfterEveryWelcomeIncludingAfterRelayRestart() throws Exception {
        startRelay(0);
        int port = relay.port();
        Semaphore welcomes = new Semaphore(0);
        RelayClient[] holder = new RelayClient[1];
        holder[0] = client(new Warnings("restart").logger, SECRET, () -> {
            holder[0].sendText(roster());
            welcomes.release();
        });
        holder[0].start();
        assertTrue(welcomes.tryAcquire(5, TimeUnit.SECONDS));
        awaitSteveReady();

        relay.stop();
        startRelay(port);
        assertTrue(welcomes.tryAcquire(5, TimeUnit.SECONDS));
        awaitSteveReady();
    }

    @Test
    void idleConnectionStaysAndSilentOneIsReplaced() throws Exception {
        startRelay(0);
        AtomicInteger cut = new AtomicInteger();
        try (ServerSocket proxy = new ServerSocket(0)) {
            forward(proxy, cut);
            Semaphore welcomes = new Semaphore(0);
            RelayClient client = client(new Warnings("silent").logger, SECRET, welcomes::release, proxy.getLocalPort(), 600);
            client.start();
            assertTrue(welcomes.tryAcquire(5, TimeUnit.SECONDS));
            Thread.sleep(1_800);
            assertEquals(1, client.attempts(), "nothing to say is not silence, the relay answers pings");

            cut.incrementAndGet();
            assertTrue(welcomes.tryAcquire(5, TimeUnit.SECONDS));
            assertEquals(2, client.attempts());
        }
    }

    @Test
    void wrongSecretBacksOffAtTheCapAndWarnsOnce() throws Exception {
        startRelay(0);
        Warnings warnings = new Warnings("secret");
        RelayClient client = client(warnings.logger, "wrong-secret-0123456789abcdef0123456789", () -> fail("welcomed with a wrong secret"));
        client.start();
        long second = awaitAttempts(client::attempts, 2);
        long third = awaitAttempts(client::attempts, 3);
        assertTrue(TimeUnit.NANOSECONDS.toMillis(third - second) >= CAP - 10, "retried after " + TimeUnit.NANOSECONDS.toMillis(third - second) + " ms");
        assertEquals(1, warnings.count("relay rejected secret or server name"), warnings.messages.toString());
    }

    @Test
    void replacedByAnotherInstanceWarnsAndBacksOffAtTheCap() throws Exception {
        startRelay(0);
        Warnings warnings = new Warnings("replaced");
        Semaphore firstWelcomed = new Semaphore(0);
        RelayClient first = client(warnings.logger, SECRET, firstWelcomed::release);
        first.start();
        assertTrue(firstWelcomed.tryAcquire(5, TimeUnit.SECONDS));

        Semaphore secondWelcomed = new Semaphore(0);
        client(new Warnings("replacer").logger, SECRET, secondWelcomed::release).start();
        assertTrue(secondWelcomed.tryAcquire(5, TimeUnit.SECONDS));
        long replacedAt = System.nanoTime();
        long retriedAt = awaitAttempts(first::attempts, 2);
        assertTrue(TimeUnit.NANOSECONDS.toMillis(retriedAt - replacedAt) >= CAP - 50, "retried after " + TimeUnit.NANOSECONDS.toMillis(retriedAt - replacedAt) + " ms");
        assertEquals(1, warnings.count("replaced"), warnings.messages.toString());
    }
}
