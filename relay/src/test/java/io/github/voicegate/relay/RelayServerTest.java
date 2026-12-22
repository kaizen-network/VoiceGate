package io.github.voicegate.relay;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.voicegate.core.Clock;
import io.github.voicegate.core.HeardFrame;
import io.github.voicegate.core.LinkCodes;
import io.github.voicegate.core.MicFrame;
import io.github.voicegate.core.ResumeToken;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class RelayServerTest {
    private static final String SECRET = "test-backend-secret-0123456789abcdef";
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final String HELLO = "{\"t\":\"hello\",\"v\":1,\"server\":\"survival\",\"secret\":\"" + SECRET + "\"}";
    private static final String BROWSER_HELLO = "{\"t\":\"hello\",\"v\":1,\"lang\":\"en\"}";

    @TempDir
    Path web;
    private RelayServer server;
    private final HttpClient http = HttpClient.newHttpClient();
    private final ResumeToken tokens = new ResumeToken(new byte[32], Clock.SYSTEM);

    @AfterEach
    void stop() {
        if (server != null) server.stop();
    }

    private void start(RelayServer.Brand brand, Duration helloTimeout, int browserQueue) throws Exception {
        Files.writeString(web.resolve("index.html"), "<p>voice page</p>");
        Hub hub = new Hub(new LinkCodes(Clock.SYSTEM, new Random(7)), tokens, new Revocations(web.resolve("revoked.txt"), Clock.SYSTEM), Clock.SYSTEM);
        server = new RelayServer(0, hub, SECRET.getBytes(StandardCharsets.UTF_8), web, brand, helloTimeout, browserQueue, 16);
        server.start();
    }

    private void start(RelayServer.Brand brand, Duration helloTimeout) throws Exception {
        start(brand, helloTimeout, 256);
    }

    private void start() throws Exception {
        start(RelayServer.Brand.fromEnv(Map.of()), Duration.ofSeconds(10));
    }

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + path)).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private Client connect(String path) throws Exception {
        return connect(path, Long.MAX_VALUE);
    }

    /** A client that reads only the first {@code reads} messages, then stops reading the socket. */
    private Client connect(String path, long reads) throws Exception {
        Client client = new Client(reads);
        http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + server.port() + path), client)
                .get(5, TimeUnit.SECONDS);
        return client;
    }

    private Client backend() throws Exception {
        Client client = connect("/backend");
        client.send(HELLO);
        client.await("welcome");
        return client;
    }

    private static final class Client implements WebSocket.Listener {
        final BlockingQueue<JsonObject> texts = new LinkedBlockingQueue<>();
        final BlockingQueue<byte[]> frames = new LinkedBlockingQueue<>();
        final CompletableFuture<Integer> closed = new CompletableFuture<>();
        private final StringBuilder text = new StringBuilder();
        private final ByteArrayOutputStream binary = new ByteArrayOutputStream();
        private final long reads;
        private WebSocket ws;

        Client(long reads) {
            this.reads = reads;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            ws = webSocket;
            webSocket.request(reads);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            text.append(data);
            if (last) {
                texts.add(JsonParser.parseString(text.toString()).getAsJsonObject());
                text.setLength(0);
            }
            return null;
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            byte[] chunk = new byte[data.remaining()];
            data.get(chunk);
            binary.writeBytes(chunk);
            if (last) {
                frames.add(binary.toByteArray());
                binary.reset();
            }
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closed.complete(statusCode);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            closed.completeExceptionally(error);
        }

        void close() {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "").join();
        }

        void send(String json) {
            ws.sendText(json, true).join();
        }

        void send(byte[] frame) {
            ws.sendBinary(ByteBuffer.wrap(frame), true).join();
        }

        /** The next text message of type {@code t}, skipping others. */
        JsonObject await(String t) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                JsonObject msg = texts.poll(100, TimeUnit.MILLISECONDS);
                if (msg != null && t.equals(msg.get("t").getAsString())) return msg;
            }
            return fail("no " + t + " message");
        }

        byte[] awaitFrame() throws InterruptedException {
            byte[] frame = frames.poll(5, TimeUnit.SECONDS);
            assertNotNull(frame, "no binary frame");
            return frame;
        }

        int closeCode() throws Exception {
            return closed.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void endToEndOverSockets() throws Exception {
        start();
        HttpResponse<String> page = get("/");
        assertEquals(200, page.statusCode());
        assertTrue(page.body().contains("voice page"));
        assertEquals(List.of("no-cache"), page.headers().allValues("Cache-Control"));
        assertEquals("nosniff", page.headers().firstValue("X-Content-Type-Options").orElse(null));
        assertEquals("no-referrer", page.headers().firstValue("Referrer-Policy").orElse(null));
        assertTrue(page.headers().firstValue("Content-Security-Policy").orElse("").contains("connect-src 'self'"));

        Client intruder = connect("/backend");
        intruder.send("{\"t\":\"hello\",\"v\":1,\"server\":\"survival\",\"secret\":\"wrong-secret-0123456789abcdef0123\"}");
        assertEquals(4001, intruder.closeCode());

        Client backend = backend();
        backend.send("{\"t\":\"presence\",\"uuid\":\"" + STEVE + "\",\"name\":\"Steve\",\"state\":\"ready\"}");

        Client browser = connect("/ws");
        browser.send(BROWSER_HELLO);
        String code = browser.await("code").get("code").getAsString();

        backend.send("{\"t\":\"link\",\"uuid\":\"" + STEVE + "\",\"name\":\"Steve\",\"code\":\"" + code + "\"}");
        assertTrue(backend.await("linkResult").get("ok").getAsBoolean());
        assertEquals(STEVE.toString(), backend.await("enable").get("uuid").getAsString());

        JsonObject linked = browser.await("linked");
        assertEquals(STEVE.toString(), linked.get("uuid").getAsString());
        assertEquals("Steve", linked.get("name").getAsString());
        JsonObject status = browser.await("status");
        assertEquals("ready", status.get("state").getAsString());
        assertEquals("survival", status.get("server").getAsString());

        byte[] mic = {0x02, 0x00, 9, 8, 7};
        browser.send(mic);
        assertArrayEquals(MicFrame.browserToBackend(STEVE, ByteBuffer.wrap(mic)), backend.awaitFrame());

        UUID channel = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
        byte[] heard = new HeardFrame(STEVE, channel, ALEX, (byte) 1, false, 24f, 1, 2, 3, 7L, new byte[] {5, 6}).encodeForRelay();
        backend.send(heard);
        assertArrayEquals(HeardFrame.stripRecipient(ByteBuffer.wrap(heard)), browser.awaitFrame());
    }

    @Test
    void backendWithoutValidHelloCloses4001() throws Exception {
        start(RelayServer.Brand.fromEnv(Map.of()), Duration.ofMillis(300));
        assertEquals(4001, connect("/backend").closeCode());

        String[] bad = {
            "{\"t\":\"hello\",\"v\":1,\"server\":\"survival\",\"secret\":\"wrong-secret-0123456789abcdef0123\"}",
            "{\"t\":\"hello\",\"v\":1,\"server\":\"survival\"}",
            "{\"t\":\"hello\",\"v\":1,\"secret\":\"" + SECRET + "\"}",
            "{\"t\":\"roster\",\"players\":[]}",
            "not json",
        };
        for (String first : bad) {
            Client client = connect("/backend");
            client.send(first);
            assertEquals(4001, client.closeCode(), first);
        }

        Client binary = connect("/backend");
        binary.send(new byte[] {0x01, 0x02});
        assertEquals(4001, binary.closeCode());
    }

    @Test
    void browserWithoutHelloCloses4000() throws Exception {
        start(RelayServer.Brand.fromEnv(Map.of()), Duration.ofMillis(300));
        assertEquals(4000, connect("/ws").closeCode());
    }

    @Test
    void nonReadingBrowserIsClosed() throws Exception {
        start(RelayServer.Brand.fromEnv(Map.of()), Duration.ofSeconds(10), 8);
        Client backend = backend();
        backend.send("{\"t\":\"presence\",\"uuid\":\"" + STEVE + "\",\"name\":\"Steve\",\"state\":\"ready\"}");
        Client browser = connect("/ws", 2);
        browser.send("{\"t\":\"hello\",\"v\":1,\"token\":\"" + tokens.issue(STEVE) + "\"}");
        browser.await("linked");
        browser.await("status");
        backend.await("enable");

        // Big messages fill the socket buffers quickly, so the outgoing queue reaches its cap.
        String pose = "{\"t\":\"pose\",\"uuid\":\"" + STEVE + "\",\"x\":0,\"pad\":\"" + "x".repeat(60_000) + "\"}";
        for (int i = 0; i < 2000; i++) {
            backend.send(pose);
            JsonObject msg = backend.texts.poll();
            if (msg != null && "disable".equals(msg.get("t").getAsString())) return;
        }
        backend.await("disable");
    }

    /** Holds the hub thread until the returned latch is counted down, so messages pile up in front of it. */
    private CountDownLatch stallHub() {
        CountDownLatch release = new CountDownLatch(1);
        server.onHubThread(() -> {
            try {
                release.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        return release;
    }

    @Test
    void floodingPageIsBoundedAndCannotHurtTheBackend() throws Exception {
        start();
        Client backend = backend();
        backend.send("{\"t\":\"presence\",\"uuid\":\"" + STEVE + "\",\"name\":\"Steve\",\"state\":\"ready\"}");
        Client browser = connect("/ws");
        browser.send("{\"t\":\"hello\",\"v\":1,\"token\":\"" + tokens.issue(STEVE) + "\"}");
        browser.await("status");
        backend.await("enable");

        CountDownLatch release = stallHub();
        byte[] mic = {0x02, 0x00, 9, 8, 7};
        int flood = 5000;
        for (int i = 0; i < flood; i++) browser.send(mic);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (server.droppedOverCap() < flood - RelayServer.BROWSER_PENDING && System.nanoTime() < deadline) Thread.sleep(10);
        assertEquals(flood - RelayServer.BROWSER_PENDING, server.droppedOverCap(), "only the cap waits for the hub, the rest is dropped");
        release.countDown();

        Thread.sleep(1000);
        int forwarded = backend.frames.size();
        assertTrue(forwarded > 0 && forwarded <= Hub.MIC_BURST + Hub.MIC_PER_SECOND, "forwarded " + forwarded);
        assertFalse(browser.closed.isDone(), "dropping audio is enough, the page may stay");

        release = stallHub();
        for (int i = 0; i < 3 * RelayServer.BROWSER_PENDING && !browser.closed.isDone(); i++) {
            try {
                browser.send("{\"t\":\"deafen\",\"on\":true}");
            } catch (RuntimeException closing) {
                break;
            }
        }
        assertEquals(4003, browser.closeCode());
        release.countDown();

        Client other = connect("/ws");
        other.send(BROWSER_HELLO);
        other.await("code");
        assertFalse(backend.closed.isDone());
        backend.send("{\"t\":\"link\",\"uuid\":\"" + ALEX + "\",\"name\":\"Alex\",\"code\":\"000000\"}");
        int deafens = 0;
        for (JsonObject msg; (msg = backend.texts.poll(5, TimeUnit.SECONDS)) != null && !"linkResult".equals(msg.get("t").getAsString()); ) {
            if ("deafen".equals(msg.get("t").getAsString())) deafens++;
        }
        assertTrue(deafens <= Hub.CONTROL_BURST, "deafen forwarded " + deafens);
    }

    @Test
    void browserMustSayHelloFirst() throws Exception {
        start();
        for (String first : new String[] {"{\"t\":\"newCode\"}", "[]"}) {
            Client client = connect("/ws");
            client.send(first);
            assertEquals(4000, client.closeCode(), first);
        }
        Client binary = connect("/ws");
        binary.send(new byte[] {0x02, 0x00});
        assertEquals(4000, binary.closeCode());

        Client oversized = connect("/ws");
        oversized.send(BROWSER_HELLO);
        oversized.await("code");
        oversized.send(new byte[3000]);
        assertEquals(1009, oversized.closeCode());

        Client longText = connect("/ws");
        longText.send(BROWSER_HELLO);
        longText.await("code");
        longText.send("{\"t\":\"newCode\",\"pad\":\"" + "x".repeat(5000) + "\"}");
        assertEquals(1009, longText.closeCode());
    }

    @Test
    void otherVersionGetsItsOwnCloseCode() throws Exception {
        start();
        Client page = connect("/ws");
        page.send("{\"t\":\"hello\",\"v\":2}");
        assertEquals(4004, page.closeCode());
        Client plugin = connect("/backend");
        plugin.send("{\"t\":\"hello\",\"v\":2,\"server\":\"survival\",\"secret\":\"" + SECRET + "\"}");
        assertEquals(4004, plugin.closeCode());
    }

    @Test
    void stoppingSaysGoodbye() throws Exception {
        start();
        Client page = connect("/ws");
        page.send(BROWSER_HELLO);
        page.await("code");
        Client plugin = backend();
        server.stop();
        assertEquals(1001, page.closeCode());
        assertEquals(1001, plugin.closeCode());
    }

    @Test
    void connectionsAreCappedPerEndpoint() throws Exception {
        start();
        Client first = connect("/ws");
        for (int i = 1; i < 16; i++) connect("/ws");
        assertEquals(1013, connect("/ws").closeCode());
        backend();

        // A place frees up once a page leaves.
        first.close();
        first.closeCode();
        Client next = connect("/ws");
        next.send(BROWSER_HELLO);
        next.await("code");
    }

    @Test
    void malformedMessagesDoNotBreakSessions() throws Exception {
        start();
        Client backend = backend();
        Client browser = connect("/ws");
        browser.send(BROWSER_HELLO);
        browser.await("code");

        for (String junk : new String[] {"{", "[1]", "null", "{\"t\":5}"}) browser.send(junk);
        browser.send("{\"t\":\"newCode\"}");
        browser.await("code");

        for (String junk : new String[] {"garbage", "{\"t\":\"presence\"}", "{\"t\":\"presence\",\"uuid\":\"nope\",\"state\":\"ready\"}", "{\"t\":\"roster\",\"players\":5}"}) {
            backend.send(junk);
        }
        backend.send(new byte[] {0x01});
        backend.send("{\"t\":\"link\",\"uuid\":\"" + STEVE + "\",\"name\":\"Steve\",\"code\":\"000000\"}");
        JsonObject result = backend.await("linkResult");
        assertFalse(result.get("ok").getAsBoolean());
        assertFalse(backend.closed.isDone());
        assertFalse(browser.closed.isDone());
    }

    @Test
    void newerBackendClosesOlderSocket() throws Exception {
        start();
        Client old = backend();
        Client fresh = backend();
        assertEquals(4002, old.closeCode());
        assertFalse(fresh.closed.isDone());
    }

    @Test
    void brandDefaults() throws Exception {
        start(RelayServer.Brand.fromEnv(Map.of("BRAND_NAME", " ")), Duration.ofSeconds(10));
        HttpResponse<String> response = get("/brand.json");
        assertEquals(200, response.statusCode());
        assertEquals("no-cache", response.headers().firstValue("Cache-Control").orElse(null));
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"));
        assertEquals("nosniff", response.headers().firstValue("X-Content-Type-Options").orElse(null));
        assertEquals(JsonParser.parseString(
                "{\"name\":\"Voice\",\"logoUrl\":null,\"accent\":\"#5b8def\",\"fontDisplay\":null,\"fontBody\":null,\"homeUrl\":null,"
                        + "\"command\":\"voice\"}"),
                JsonParser.parseString(response.body()));
    }

    @Test
    void brandFromEnv() throws Exception {
        start(RelayServer.Brand.fromEnv(Map.of(
                "BRAND_NAME", "Example Voice",
                "BRAND_LOGO_URL", "https://example.com/logo.png",
                "BRAND_ACCENT", "#ff8800",
                "BRAND_FONT_DISPLAY", "Space Grotesk",
                "BRAND_FONT_BODY", "Inter",
                "BRAND_HOME_URL", "https://example.com",
                "VOICE_COMMAND", "vc")), Duration.ofSeconds(10));
        assertEquals(JsonParser.parseString(
                "{\"name\":\"Example Voice\",\"logoUrl\":\"https://example.com/logo.png\",\"accent\":\"#ff8800\","
                        + "\"fontDisplay\":\"Space Grotesk\",\"fontBody\":\"Inter\",\"homeUrl\":\"https://example.com\",\"command\":\"vc\"}"),
                JsonParser.parseString(get("/brand.json").body()));
    }

    @Test
    void invalidVoiceCommandIsRejected() {
        for (String bad : new String[] {"/voice", "Voice", "voice chat", "a".repeat(33), "v;c"}) {
            assertThrows(IllegalArgumentException.class, () -> RelayServer.Brand.fromEnv(Map.of("VOICE_COMMAND", bad)), bad);
        }
        assertEquals("voice-chat_2", RelayServer.Brand.fromEnv(Map.of("VOICE_COMMAND", "voice-chat_2")).command());
    }
}
