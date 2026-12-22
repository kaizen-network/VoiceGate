package io.github.voicegate.paper;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import io.github.voicegate.core.Protocol;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The connection to the relay's backend endpoint, reconnecting on its own with backoff.
 * <p>
 * The callbacks run on the HTTP client's thread, never the server thread, so they must not touch Bukkit directly ({@link RelayRouter} moves text handlers to the main thread). Nothing is queued across reconnects: frames sent while not welcomed are dropped, and after each welcome {@code onWelcome} sends whatever the relay needs to know afresh.
 */
final class RelayClient {
    // About a second of what a busy server sends: 30 web players each hearing 6 speakers is 9000 audio frames a second (the load bench), at 100 to 200 bytes each, so a full queue holds under 2 MB. The reserve keeps room for control messages.
    static final int QUEUE = 8192;
    static final int CONTROL_RESERVE = 1024;
    private static final long[] BACKOFF = {1_000, 2_000, 4_000, 8_000, 15_000};
    private static final int CLOSE_UNAUTHORIZED = 4001;
    private static final int CLOSE_REPLACED = 4002;
    private static final int CLOSE_VERSION = 4004;
    // The relay answers a ping at once, so a connection silent for this long is dead even if nothing said so: the JDK's WebSocket never reports a connection that the relay drops without a close frame while a message is still being handed over.
    private static final long SILENT_LIMIT = 15_000;

    private final Logger log;
    private final URI url;
    private final String server;
    private final String hello;
    private final Consumer<JsonObject> onText;
    private final Consumer<ByteBuffer> onBinary;
    private final Runnable onWelcome;
    private final long[] backoff;
    private final long silentLimit;
    private final ScheduledExecutorService thread;
    private final HttpClient http;
    private final AtomicInteger attempts = new AtomicInteger();
    private volatile Connection current;
    private volatile boolean closed;
    // Client thread only.
    private int failures;
    private boolean warnedLost;
    private boolean warnedRejected;

    RelayClient(Logger log, URI url, String server, String secret,
                Consumer<JsonObject> onText, Consumer<ByteBuffer> onBinary, Runnable onWelcome) {
        this(log, url, server, secret, onText, onBinary, onWelcome, BACKOFF, SILENT_LIMIT);
    }

    RelayClient(Logger log, URI url, String server, String secret,
                Consumer<JsonObject> onText, Consumer<ByteBuffer> onBinary, Runnable onWelcome, long[] backoff, long silentLimit) {
        this.log = log;
        this.url = url;
        this.server = server;
        JsonObject msg = new JsonObject();
        msg.addProperty("t", "hello");
        msg.addProperty("v", Protocol.VERSION);
        msg.addProperty("server", server);
        msg.addProperty("secret", secret);
        this.hello = msg.toString();
        this.onText = onText;
        this.onBinary = onBinary;
        this.onWelcome = onWelcome;
        this.backoff = backoff.clone();
        this.silentLimit = silentLimit;
        this.thread = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "VoiceGate relay");
            t.setDaemon(true);
            return t;
        });
        this.http = HttpClient.newBuilder().executor(thread).connectTimeout(Duration.ofSeconds(10)).build();
    }

    void start() {
        run(this::connect);
        thread.scheduleWithFixedDelay(this::watchdog, silentLimit / 3, silentLimit / 3, TimeUnit.MILLISECONDS);
    }

    /** Sends a control message, or drops it if not welcomed. Poses may also be dropped when the queue is busy. Any thread. */
    void sendText(JsonObject msg) {
        Connection c = current;
        if (c == null || !c.welcomed) return;
        if (msg.get("t") instanceof JsonPrimitive t && "pose".equals(t.getAsString())) c.out.droppable(msg.toString());
        else c.out.text(msg.toString());
    }

    /** Sends an audio frame, or drops it if not welcomed or the queue is full. Any thread. */
    void sendBinary(byte[] frame) {
        Connection c = current;
        if (c != null && c.welcomed) c.out.audio(frame);
    }

    /** True while welcomed by the relay. Any thread. */
    boolean connected() {
        Connection c = current;
        return c != null && c.welcomed && !c.ended.get();
    }

    void close() {
        closed = true;
        Connection c = current;
        // The relay treats a dropped connection like a clean close, and waiting for a close handshake would slow shutdown.
        if (c != null) c.end();
        thread.shutdownNow();
        http.shutdownNow();
    }

    /** Connection attempts so far, for tests. */
    int attempts() {
        return attempts.get();
    }

    private void run(Runnable task) {
        try {
            thread.execute(task);
        } catch (RejectedExecutionException ignored) {
            // Closed.
        }
    }

    private void connect() {
        if (closed) return;
        attempts.incrementAndGet();
        Connection c = new Connection();
        current = c;
        http.newWebSocketBuilder().buildAsync(url, c).whenComplete((ws, error) -> {
            if (error != null) c.lost(-1, error);
        });
    }

    private void watchdog() {
        Connection c = current;
        if (c == null) return;
        if (System.currentTimeMillis() - c.lastHeard > silentLimit) {
            c.lost(-1, new IllegalStateException("no answer from the relay"));
        } else if (c.welcomed) {
            // A failed ping needs no handling: no answer comes, and the next runs notice.
            c.ws.sendPing(ByteBuffer.allocate(0));
        }
    }

    private void welcomed() {
        failures = 0;
        warnedLost = false;
        warnedRejected = false;
        log.info("Connected to the relay as " + server);
    }

    private void retry(int code, Throwable error) {
        if (closed) return;
        long cap = backoff[backoff.length - 1];
        long delay;
        if (code == CLOSE_UNAUTHORIZED) {
            if (!warnedRejected) log.warning("The relay rejected secret or server name; check secret and server-name in config.yml");
            warnedRejected = true;
            delay = cap;
        } else if (code == CLOSE_VERSION) {
            if (!warnedRejected) log.warning("The relay runs another VoiceGate version; update the relay and this plugin to the same version");
            warnedRejected = true;
            delay = cap;
        } else if (code == CLOSE_REPLACED) {
            log.warning("Another server connected to the relay as " + server + " and replaced this one; give each server its own server-name");
            delay = cap;
        } else {
            if (!warnedLost) log.warning("No connection to the relay at " + url + " (" + (error == null ? "closed with code " + code : error) + "), retrying");
            warnedLost = true;
            delay = backoff[Math.min(failures, backoff.length - 1)];
        }
        failures++;
        thread.schedule(this::connect, delay, TimeUnit.MILLISECONDS);
    }

    private static JsonObject parse(String text) {
        try {
            JsonElement e = JsonParser.parseString(text);
            return e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (JsonParseException e) {
            return null;
        }
    }

    private final class Connection implements WebSocket.Listener {
        final AtomicBoolean ended = new AtomicBoolean();
        volatile boolean welcomed;
        volatile long lastHeard = System.currentTimeMillis();
        private volatile WebSocket ws;
        /** Set before the hello goes out, so it is there once welcomed. */
        volatile SendQueue out;
        // Listener callbacks are sequential, so these need no lock.
        private final StringBuilder text = new StringBuilder();
        private ByteArrayOutputStream binary;

        @Override public void onOpen(WebSocket webSocket) {
            ws = webSocket;
            if (closed || ended.get()) {
                webSocket.abort();
                return;
            }
            out = new SendQueue(webSocket, QUEUE, CONTROL_RESERVE, thread, error -> lost(-1, error));
            out.text(hello);
            webSocket.request(1);
        }

        @Override public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            lastHeard = System.currentTimeMillis();
            text.append(data);
            if (last) {
                JsonObject msg = parse(text.toString());
                text.setLength(0);
                if (msg != null) text(msg);
            }
            webSocket.request(1);
            return null;
        }

        @Override public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            lastHeard = System.currentTimeMillis();
            if (binary == null && last) {
                // The JDK may reuse its buffer once this returns, so handlers get a copy.
                ByteBuffer copy = ByteBuffer.allocate(data.remaining()).put(data).flip();
                if (welcomed) deliver(() -> onBinary.accept(copy));
            } else {
                if (binary == null) binary = new ByteArrayOutputStream();
                byte[] part = new byte[data.remaining()];
                data.get(part);
                binary.writeBytes(part);
                if (last) {
                    ByteBuffer whole = ByteBuffer.wrap(binary.toByteArray());
                    binary = null;
                    if (welcomed) deliver(() -> onBinary.accept(whole));
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override public CompletionStage<?> onPing(WebSocket webSocket, ByteBuffer message) {
            lastHeard = System.currentTimeMillis();
            webSocket.request(1);
            return null;
        }

        @Override public CompletionStage<?> onPong(WebSocket webSocket, ByteBuffer message) {
            lastHeard = System.currentTimeMillis();
            webSocket.request(1);
            return null;
        }

        @Override public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            lost(statusCode, null);
            return null;
        }

        @Override public void onError(WebSocket webSocket, Throwable error) {
            lost(-1, error);
        }

        private void text(JsonObject msg) {
            if (welcomed) {
                if (!ended.get()) deliver(() -> onText.accept(msg));
            } else if (msg.get("t") instanceof JsonPrimitive t && "welcome".equals(t.getAsString()) && !ended.get()) {
                welcomed = true;
                run(RelayClient.this::welcomed);
                deliver(onWelcome);
            }
        }

        private void deliver(Runnable handler) {
            try {
                handler.run();
            } catch (RuntimeException e) {
                log.log(Level.WARNING, "A relay message handler failed", e);
            }
        }

        /** Stops this connection without reconnecting. */
        void end() {
            ended.set(true);
            SendQueue q = out;
            if (q != null) q.stop();
            WebSocket w = ws;
            if (w != null) w.abort();
        }

        /** Stops this connection and schedules the next attempt, once. */
        void lost(int code, Throwable error) {
            if (!ended.compareAndSet(false, true)) return;
            SendQueue q = out;
            if (q != null) q.stop();
            WebSocket w = ws;
            if (w != null) w.abort();
            run(() -> retry(code, error));
        }
    }
}
