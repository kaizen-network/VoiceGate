package io.github.voicegate.relay;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import io.github.voicegate.core.Protocol;
import io.javalin.Javalin;
import io.javalin.http.staticfiles.Location;
import io.javalin.websocket.WsConfig;
import io.javalin.websocket.WsContext;
import org.eclipse.jetty.websocket.api.Callback;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.channels.WritePendingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Serves the page, {@code /brand.json} and the two WebSocket endpoints, running every {@link Hub} call on one thread. */
public final class RelayServer {
    private static final Logger LOG = LoggerFactory.getLogger(RelayServer.class);
    private static final int CLOSE_BAD_HELLO = 4000;
    private static final int CLOSE_UNAUTHORIZED = 4001;
    /** Sent when a peer stops reading and its outgoing queue fills up, or floods the relay with messages. */
    private static final int CLOSE_TOO_SLOW = 4003;
    /** The peer speaks another protocol version: a page left open since before an update, or a plugin that was not updated. */
    private static final int CLOSE_VERSION = 4004;
    private static final int CLOSE_FULL = 1013;
    private static final int CLOSE_GOING_AWAY = 1001;
    /** How long a closed peer gets to answer the close frame before its socket is dropped. */
    private static final int CLOSE_GRACE_SECONDS = 5;
    // Far above any real use; it bounds what someone opening connections in a loop can take up.
    static final int MAX_CONNECTIONS = 2000;
    // Outgoing frames a peer may fall behind by, about a second each: a page hearing 30 speakers gets 1500 frames a second, and a game server link carries 50 mic frames a second for each web player talking (80 at once).
    static final int BROWSER_QUEUE = 1536;
    private static final int BACKEND_QUEUE = 4096;
    // Incoming messages waiting for the hub thread. At the cap audio is dropped; at twice the cap (only control messages get it there) the link closes, so a flooding peer cannot grow the queue without bound. A game server sends far more than a page.
    static final int BROWSER_PENDING = 512;
    private static final int BACKEND_PENDING = 4096;
    // Pages only send short control messages; the larger limit is for a game server's roster.
    private static final int BROWSER_MAX_TEXT = 4096;
    // A roster names everyone on a game server in one message, about 90 bytes a player. 64 KiB held some 700.
    private static final int BACKEND_MAX_TEXT = 1024 * 1024;
    private static final int LOGGED_REJECTS = 5;
    private static final long COUNTS_EVERY_MINUTES = 5;
    private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F.]*:[0-9a-fA-F:.]*");
    private static final JsonPrimitive VERSION = new JsonPrimitive(Protocol.VERSION);
    private static final String CSP = "default-src 'self'; style-src 'self' https://fonts.googleapis.com; "
            + "font-src 'self' https://fonts.gstatic.com; img-src 'self' https: data:; connect-src 'self'; "
            + "object-src 'none'; base-uri 'none'; frame-ancestors 'none'";

    /** Page branding from the {@code BRAND_*} environment variables. */
    public record Brand(String name, String logoUrl, String accent, String theme, String fontDisplay, String fontBody, String homeUrl,
                        String command, String language) {
        private static final Pattern COMMAND = Pattern.compile("[a-z0-9_-]{1,32}");
        private static final Set<String> THEMES = Set.of("auto", "light", "dark");

        /** @throws IllegalArgumentException if {@code VOICE_COMMAND} or {@code BRAND_THEME} has a value the page cannot use */
        public static Brand fromEnv(Map<String, String> env) {
            String command = env(env, "VOICE_COMMAND", "voice");
            if (!COMMAND.matcher(command).matches()) {
                throw new IllegalArgumentException("VOICE_COMMAND must be 1 to 32 characters of a-z, 0-9, _ or -, without the slash");
            }
            String theme = env(env, "BRAND_THEME", "auto").toLowerCase(Locale.ROOT);
            if (!THEMES.contains(theme)) throw new IllegalArgumentException("BRAND_THEME must be auto, light or dark");
            return new Brand(
                    env(env, "BRAND_NAME", "Voice"),
                    env(env, "BRAND_LOGO_URL", null),
                    env(env, "BRAND_ACCENT", "#22b8cf"),
                    theme,
                    env(env, "BRAND_FONT_DISPLAY", null),
                    env(env, "BRAND_FONT_BODY", null),
                    env(env, "BRAND_HOME_URL", null),
                    command,
                    env(env, "DEFAULT_LANGUAGE", "en").toLowerCase(Locale.ROOT));
        }

        // Blank counts as unset, since compose files often pass "VAR=" for an optional value.
        private static String env(Map<String, String> env, String key, String fallback) {
            String value = env.get(key);
            return value == null || value.isBlank() ? fallback : value.strip();
        }

        String json(PageFiles files) {
            JsonObject out = new JsonObject();
            out.addProperty("name", name);
            out.addProperty("logoUrl", logoUrl == null ? files.logo() : logoUrl);
            out.addProperty("iconUrl", files.icon());
            out.addProperty("cssUrl", files.css());
            out.addProperty("accent", accent);
            out.addProperty("theme", theme);
            out.addProperty("fontDisplay", fontDisplay);
            out.addProperty("fontBody", fontBody);
            out.addProperty("homeUrl", homeUrl);
            out.addProperty("command", command);
            out.addProperty("language", language);
            out.add("languages", files.languageList());
            return out.toString();
        }
    }

    private abstract class Link implements Callback {
        final WsContext ctx;
        /** Set once the hub has been told this link closed, or it was rejected before the hub knew it. */
        final AtomicBoolean closed = new AtomicBoolean();
        /** Messages from this link queued for the hub thread. */
        final AtomicInteger pending = new AtomicInteger();
        final int maxPending;
        /** Where the connection comes from, or null when the relay was not told how to find out. */
        String address;

        Link(WsContext ctx, int maxPending) {
            this.ctx = ctx;
            this.maxPending = maxPending;
        }

        /** True once a valid hello arrived. Hub thread only. */
        abstract boolean accepted();

        /** Closes a link the hub never accepted, so its later close event and queued messages never reach the hub. */
        abstract void reject(String why);

        abstract void rejectVersion();

        abstract void hubClosed();

        // Async sends so one slow socket cannot stall the hub thread. Never throws: a throw midway through a hub call would leave its maps half updated.
        public void sendText(String json) {
            try {
                ctx.session.sendText(json, this);
            } catch (RuntimeException ignored) {
                // The socket is closing; its close event is on the way.
            }
        }

        public void sendBinary(byte[] frame) {
            try {
                ctx.session.sendBinary(ByteBuffer.wrap(frame), this);
            } catch (RuntimeException ignored) {
                // The socket is closing; its close event is on the way.
            }
        }

        public void close(int code) {
            closeAndDrop(ctx, code);
        }

        /**
         * A send failed. A full outgoing queue means the peer stopped reading: dropping frames would lose control messages while the session looks fine, so the session goes. The hub is told now, because a peer that does not read never answers the close frame, and Jetty's own close event can lag by the idle timeout. Any other failure is a socket already closing: that goes through the hub's queue like the close event, so what the peer sent before it left is still handled.
         */
        @Override
        public void fail(Throwable cause) {
            if (cause instanceof WritePendingException) {
                LOG.debug("Closing a connection that stopped reading");
                close(CLOSE_TOO_SLOW);
                lost(this);
            } else {
                hubThread.execute(() -> lost(this));
            }
        }
    }

    private final class Browser extends Link implements BrowserLink {
        /** Hub thread only. */
        boolean greeted;

        Browser(WsContext ctx) {
            super(ctx, BROWSER_PENDING);
        }

        @Override
        public String id() {
            return ctx.sessionId();
        }

        @Override
        boolean accepted() {
            return greeted;
        }

        @Override
        void reject(String why) {
            closed.set(true);
            close(CLOSE_BAD_HELLO);
        }

        @Override
        void rejectVersion() {
            closed.set(true);
            close(CLOSE_VERSION);
        }

        @Override
        void hubClosed() {
            hub.onBrowserClosed(this);
        }
    }

    private final class Backend extends Link implements BackendLink {
        /** Null until a valid hello. Hub thread only. */
        String server;

        Backend(WsContext ctx) {
            super(ctx, BACKEND_PENDING);
        }

        @Override
        public String server() {
            return server;
        }

        @Override
        boolean accepted() {
            return server != null;
        }

        @Override
        void reject(String why) {
            reject(why, CLOSE_UNAUTHORIZED);
        }

        @Override
        void rejectVersion() {
            reject("it runs another VoiceGate version", CLOSE_VERSION);
        }

        private void reject(String why, int code) {
            // Anyone can knock on this endpoint, so after the first few the warnings become a periodic count.
            if (rejects.incrementAndGet() <= LOGGED_REJECTS) LOG.warn("Rejected a game server connection: {}", why);
            else quietRejects.incrementAndGet();
            closed.set(true);
            close(code);
        }

        @Override
        void hubClosed() {
            if (server == null) return;
            // Not for a link that a newer one replaced: that game server is still connected.
            if (!connectedElsewhere(this, server)) LOG.info("Game server {} disconnected", server);
            hub.onBackendClosed(this);
        }
    }

    private final int port;
    private final Hub hub;
    private final byte[] backendSecret;
    private final Path webRoot;
    private final PageFiles files;
    private final String brandJson;
    private final Limits limits;
    private final ScheduledExecutorService hubThread = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "voicegate-hub"));
    private final Map<String, Browser> browsers = new ConcurrentHashMap<>();
    private final Map<String, Backend> backends = new ConcurrentHashMap<>();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong rejects = new AtomicLong();
    private final AtomicLong quietRejects = new AtomicLong();
    private final AtomicLong overCap = new AtomicLong();
    private Javalin app;

    /**
     * @param addressHeader the request header in which the reverse proxy passes on who connects, or null to not limit addresses. The relay only sees the proxy itself, so without it every player would share one address.
     * @param perAddress    connections one address may have open on each endpoint; players on one mobile network can share an address
     */
    public record Limits(Duration helloTimeout, int browserQueue, int connections, String addressHeader, int perAddress) {
        static final int PER_ADDRESS = 60;

        /** @throws IllegalArgumentException if {@code MAX_PER_ADDRESS} is not a positive number */
        public static Limits fromEnv(Map<String, String> env) {
            String max = Brand.env(env, "MAX_PER_ADDRESS", Integer.toString(PER_ADDRESS));
            if (!max.matches("[1-9][0-9]{0,5}")) throw new IllegalArgumentException("MAX_PER_ADDRESS must be a number of 1 or more");
            return new Limits(Duration.ofSeconds(10), BROWSER_QUEUE, MAX_CONNECTIONS, Brand.env(env, "CLIENT_IP_HEADER", null), Integer.parseInt(max));
        }
    }

    /** @param custom the owner's page files, see {@link PageFiles}; it does not have to exist */
    public RelayServer(int port, Hub hub, byte[] backendSecret, Path webRoot, Path custom, Brand brand, Limits limits) {
        this.port = port;
        this.hub = hub;
        this.backendSecret = backendSecret.clone();
        this.webRoot = webRoot;
        this.files = PageFiles.load(webRoot, custom);
        if (!files.hasLanguage(brand.language())) LOG.warn("DEFAULT_LANGUAGE {} has no language file, so the page falls back to English", brand.language());
        this.brandJson = brand.json(files);
        this.limits = limits;
    }

    public void start() {
        app = Javalin.create(cfg -> {
            cfg.startup.showJavalinBanner = false;
            cfg.staticFiles.add(files -> {
                files.hostedPath = "/";
                files.directory = webRoot.toAbsolutePath().toString();
                files.location = Location.EXTERNAL;
                // Not no-cache or max-age=0: Cloudflare's Browser Cache TTL raises those to days, and players would keep an old page after an update.
                files.headers = Map.of("Cache-Control", "no-store");
            });
            cfg.jetty.modifyWebSocketServletFactory(factory -> {
                factory.setIdleTimeout(Duration.ofSeconds(120));
                factory.setMaxBinaryMessageSize(2048);
                factory.setMaxTextMessageSize(64 * 1024);
            });
            cfg.routes.before(ctx -> {
                ctx.header("X-Content-Type-Options", "nosniff");
                ctx.header("Referrer-Policy", "no-referrer");
                ctx.header("Content-Security-Policy", CSP);
            });
            cfg.routes.get("/brand.json", ctx -> ctx.header("Cache-Control", "no-cache").contentType("application/json").result(brandJson));
            files.assets().forEach((path, file) ->
                    cfg.routes.get(path, ctx -> ctx.header("Cache-Control", "no-store").contentType(file.type()).result(file.body())));
            cfg.routes.ws("/ws", ws -> endpoint(ws, browsers, Browser::new, limits.browserQueue(), this::browserText, this::browserBinary));
            cfg.routes.ws("/backend", ws -> endpoint(ws, backends, Backend::new, BACKEND_QUEUE, this::backendText, this::backendBinary));
        }).start(port);
        hubThread.scheduleAtFixedRate(this::logCounts, COUNTS_EVERY_MINUTES, COUNTS_EVERY_MINUTES, TimeUnit.MINUTES);
        LOG.info("Relay listening on port {}", app.port());
    }

    public void stop() {
        // Jetty only drops the sockets, which the plugin's HTTP client can miss when a message arrived just before.
        Stream.concat(browsers.values().stream(), backends.values().stream()).forEach(link -> link.close(CLOSE_GOING_AWAY));
        if (app != null) app.stop();
        hubThread.shutdown();
    }

    /** The bound port, useful when started on port 0. */
    public int port() {
        return app.port();
    }

    /** Runs a task on the hub thread, so tests can hold it up. */
    void onHubThread(Runnable task) {
        hubThread.execute(task);
    }

    /** Audio frames dropped over a queue limit since the last periodic log line. */
    long droppedOverCap() {
        return overCap.get();
    }

    /** Hub thread. Counts only, never content. */
    private void logCounts() {
        LOG.info("{} browser and {} game server connections; dropped in the last {} minutes: {} audio frames over a queue limit, {} browser messages over a rate limit",
                browsers.size(), backends.size(), COUNTS_EVERY_MINUTES, overCap.getAndSet(0), hub.takeLimited());
        long quiet = quietRejects.getAndSet(0);
        if (quiet > 0) LOG.warn("Rejected {} more game server connections in the last {} minutes", quiet, COUNTS_EVERY_MINUTES);
    }

    private <L extends Link> void endpoint(WsConfig ws, Map<String, L> links, Function<WsContext, L> create, int maxQueued,
                                           BiConsumer<L, JsonObject> onText, BiConsumer<L, ByteBuffer> onBinary) {
        ws.onConnect(ctx -> {
            // Per endpoint, so a flood of pages cannot keep the game servers out.
            String address = limits.addressHeader() == null ? null
                    : address(ctx.session.getUpgradeRequest().getHeaders(limits.addressHeader()));
            if (links.size() >= limits.connections()
                    || address != null && links.values().stream().filter(other -> address.equals(other.address)).count() >= limits.perAddress()) {
                closeAndDrop(ctx, CLOSE_FULL);
                return;
            }
            ctx.enableAutomaticPings(30, TimeUnit.SECONDS);
            ctx.session.setMaxOutgoingFrames(maxQueued);
            L link = create.apply(ctx);
            link.address = address;
            if (link instanceof Browser) ctx.session.setMaxTextMessageSize(BROWSER_MAX_TEXT);
            links.put(ctx.sessionId(), link);
            hubThread.schedule(() -> {
                if (!link.closed.get() && !link.accepted()) link.reject("no hello in time");
            }, limits.helloTimeout().toMillis(), TimeUnit.MILLISECONDS);
        });
        ws.onMessage(ctx -> {
            L link = links.get(ctx.sessionId());
            if (link == null || link.closed.get()) return;
            if (link.pending.get() >= 2 * link.maxPending) {
                LOG.debug("Closing a connection that sends faster than the relay can handle");
                link.close(CLOSE_TOO_SLOW);
                lost(link);
                return;
            }
            JsonObject msg = parse(ctx.message());
            onHub(link, () -> onText.accept(link, msg));
        });
        ws.onBinaryMessage(ctx -> {
            L link = links.get(ctx.sessionId());
            if (link == null || link.closed.get()) return;
            if (link.pending.get() >= link.maxPending) {
                overCap.incrementAndGet();
                return;
            }
            // Copied because Jetty may reuse its buffer once this callback returns, and the hub reads it later.
            ByteBuffer data = ctx.data().duplicate();
            ByteBuffer frame = ByteBuffer.allocate(data.remaining()).put(data).flip();
            onHub(link, () -> onBinary.accept(link, frame));
        });
        ws.onClose(ctx -> {
            L link = links.remove(ctx.sessionId());
            // Through the hub's queue, so what the peer sent before it closed is still handled: a page may unlink and leave at once.
            if (link != null) hubThread.execute(() -> lost(link));
        });
        ws.onError(ctx -> LOG.debug("WebSocket error: {}", ctx.error() == null ? "unknown" : ctx.error().getClass().getSimpleName()));
    }

    /**
     * The address in a proxy's header, or null if there is none. Always the last entry of the last line: that one was added by our own proxy, while everything before it can be made up. For IPv6 the first half, because one connection usually comes with a whole /64 to pick from.
     */
    static String address(List<String> lines) {
        if (lines == null || lines.isEmpty()) return null;
        String line = lines.getLast();
        String last = line.substring(line.lastIndexOf(',') + 1).strip();
        // Some proxies add the port, which is another one for every connection.
        if (last.startsWith("[") && last.indexOf(']') > 0) last = last.substring(1, last.indexOf(']'));
        else if (last.indexOf(':') > 0 && last.indexOf(':') == last.lastIndexOf(':')) last = last.substring(0, last.indexOf(':'));
        if (last.isEmpty()) return null;
        // Only what looks like an IPv6 address is parsed, so a name is never looked up.
        if (!IPV6.matcher(last).matches()) return last;
        try {
            byte[] bytes = InetAddress.getByName(last).getAddress();
            return HexFormat.of().formatHex(bytes, 0, Math.min(bytes.length, 8));
        } catch (UnknownHostException e) {
            return last;
        }
    }

    /** Closes politely, then drops the socket, so a peer that ignores the close frame cannot keep it open. */
    private void closeAndDrop(WsContext ctx, int code) {
        try {
            ctx.closeSession(code, "");
            hubThread.schedule(ctx.session::disconnect, CLOSE_GRACE_SECONDS, TimeUnit.SECONDS);
        } catch (RuntimeException ignored) {
            // Already closed.
        }
    }

    /** Whether another open link belongs to this game server. Hub thread only. */
    private boolean connectedElsewhere(Backend link, String server) {
        return backends.values().stream().anyMatch(other -> other != link && !other.closed.get() && server.equals(other.server));
    }

    /** Tells the hub a link is gone, once. */
    private void lost(Link link) {
        // The flag is set before queueing, so a message queued earlier but run later is dropped and close stays the last event.
        if (link.closed.compareAndSet(false, true)) hubThread.execute(() -> guarded(link, link::hubClosed));
    }

    private void onHub(Link link, Runnable task) {
        link.pending.incrementAndGet();
        hubThread.execute(() -> {
            link.pending.decrementAndGet();
            if (!link.closed.get()) guarded(link, task);
        });
    }

    private void guarded(Link link, Runnable task) {
        try {
            task.run();
        } catch (RuntimeException e) {
            drop(link, e.getClass().getSimpleName());
        }
    }

    // Any page can send junk, so browser drops log at debug; a game server sending junk is a bug worth a warning.
    private void drop(Link link, String why) {
        long total = dropped.incrementAndGet();
        if (link instanceof Backend) LOG.warn("Dropped a game server message the relay could not handle ({}, {} so far)", why, total);
        else LOG.debug("Dropped a browser message the relay could not handle ({}, {} so far)", why, total);
    }

    private void backendText(Backend link, JsonObject msg) {
        if (link.server != null) {
            if (msg == null) drop(link, "not a JSON object");
            else hub.onBackendText(link, msg);
            return;
        }
        if (wrongVersion(msg)) {
            link.rejectVersion();
            return;
        }
        String server = msg == null ? null : Hub.str(msg, "server");
        String secret = msg == null ? null : Hub.str(msg, "secret");
        if (!isHello(msg) || server == null || secret == null
                || !MessageDigest.isEqual(secret.getBytes(StandardCharsets.UTF_8), backendSecret)) {
            link.reject("bad hello");
            return;
        }
        if (connectedElsewhere(link, server)) {
            LOG.warn("Game server {} connected again and replaced its older connection; if this repeats, two servers use this server-name", server);
        } else {
            LOG.info("Game server {} connected", server);
        }
        link.server = server;
        // Only now: anyone can reach this endpoint, and until here a small message is all it has to read.
        link.ctx.session.setMaxTextMessageSize(BACKEND_MAX_TEXT);
        hub.onBackendHello(link);
    }

    private void backendBinary(Backend link, ByteBuffer frame) {
        if (link.server == null) link.reject("audio before hello");
        else hub.onBackendBinary(link, frame);
    }

    private void browserText(Browser link, JsonObject msg) {
        if (!link.greeted) {
            if (wrongVersion(msg)) {
                link.rejectVersion();
                return;
            }
            if (!isHello(msg)) {
                link.reject("bad hello");
                return;
            }
            link.greeted = true;
        }
        if (msg == null) drop(link, "not a JSON object");
        else hub.onBrowserText(link, msg);
    }

    private void browserBinary(Browser link, ByteBuffer frame) {
        if (!link.greeted) link.reject("audio before hello");
        else hub.onBrowserBinary(link, frame);
    }

    private static boolean isHello(JsonObject msg) {
        return msg != null && "hello".equals(Hub.str(msg, "t"));
    }

    private static boolean wrongVersion(JsonObject msg) {
        return isHello(msg) && !VERSION.equals(msg.get("v"));
    }

    /** The message as a JSON object, or null if it is not one. */
    private static JsonObject parse(String text) {
        try {
            JsonElement e = JsonParser.parseString(text);
            return e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (JsonParseException e) {
            return null;
        }
    }
}
