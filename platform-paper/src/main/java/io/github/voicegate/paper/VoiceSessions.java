package io.github.voicegate.paper;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import io.github.voicegate.core.MicFrame;
import io.github.voicegate.paper.PositionCache.Pose;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * The web players bridged into Simple Voice Chat on this server. Everything runs on the main thread except {@link #onMic}, because SVC senders and listeners may only be registered and unregistered there.
 * <p>
 * Sessions outlive a lost relay connection, and their frames are simply dropped while disconnected. After the next roster the relay sends {@code enable} again for each player whose page is back (a no-op for a running session) and {@code disable} for the rest, so a session whose page is gone ends.
 * <p>
 * SVC announces a change of the connected or disabled state to every player with the mod, even those who cannot see this player.
 * So nothing is announced while anyone cannot, or web voice would give a vanished player away.
 */
final class VoiceSessions {
    /** Who can see whom. Called on the main thread. */
    interface Visibility {
        /** The players this one cannot see, because they are vanished or spectating. */
        Set<UUID> hiddenFrom(UUID viewer);

        boolean hiddenFromAnyone(UUID player);
    }

    // Default true like SVC's own; a String check falls back to op-only because SVC's plugin.yml gives no default.
    static final Permission LISTEN_PERMISSION = new Permission("voicechat.listen", PermissionDefault.TRUE);
    static final int MAX_NAMES_PER_MESSAGE = 50;
    static final int MAX_NAMED = 500;

    private final Supplier<VoicechatServerApi> voicechat;
    private final PositionCache positions;
    private final Predicate<UUID> ready;
    private final Predicate<UUID> canListen;
    private final Visibility visibility;
    private final Function<UUID, String> names;
    private final Consumer<JsonObject> text;
    private final Consumer<byte[]> binary;
    private final Consumer<String> warn;
    private final Map<UUID, VoiceSession> sessions = new ConcurrentHashMap<>();
    /** Players whose web voice ended while someone could not see them. */
    private final Set<UUID> unannouncedEnds = new HashSet<>();
    private final List<Consumer<UUID>> enabledHandlers = new ArrayList<>();
    private final List<Consumer<UUID>> disabledHandlers = new ArrayList<>();

    /**
     * @param voicechat SVC's server API, or null while SVC has not started
     * @param ready whether {@link Presence} last reported the player as ready (online here, no mod)
     * @param canListen whether the player has {@link #LISTEN_PERMISSION}, asked on the main thread
     * @param names the name of an online player, or null for anything else, asked on the main thread
     */
    VoiceSessions(Supplier<VoicechatServerApi> voicechat, PositionCache positions, Predicate<UUID> ready, Predicate<UUID> canListen,
                  Visibility visibility, Function<UUID, String> names, Consumer<JsonObject> text, Consumer<byte[]> binary, Consumer<String> warn) {
        this.voicechat = voicechat;
        this.positions = positions;
        this.ready = ready;
        this.canListen = canListen;
        this.visibility = visibility;
        this.names = names;
        this.text = text;
        this.binary = binary;
        this.warn = warn;
    }

    /** Handles the relay's enable, disable and deafen messages and mic frames. Every field is checked, since it comes off the network. */
    void listen(RelayRouter router) {
        router.on("enable", msg -> withUuid(msg, this::enable));
        router.on("disable", msg -> withUuid(msg, this::disable));
        router.on("deafen", msg -> {
            if (msg.get("on") instanceof JsonElement on && on.isJsonPrimitive() && on.getAsJsonPrimitive().isBoolean()) {
                withUuid(msg, uuid -> onDeafen(uuid, on.getAsBoolean()));
            }
        });
        router.onBinary(frame -> {
            MicFrame mic;
            try {
                mic = MicFrame.decodeFromRelay(frame);
            } catch (IllegalArgumentException malformed) {
                return;
            }
            onMic(mic);
        });
    }

    /** Called with the player's UUID on the main thread after a session starts, and again when another page takes it over. */
    void onEnabled(Consumer<UUID> handler) {
        enabledHandlers.add(handler);
    }

    /** Called with the player's UUID on the main thread after a session ends. */
    void onDisabled(Consumer<UUID> handler) {
        disabledHandlers.add(handler);
    }

    void enable(UUID player) {
        VoiceSession running = sessions.get(player);
        if (running != null) {
            // The relay sends enable again for a new tab and after a reconnect; that page has not seen the names, or they were dropped while disconnected.
            running.named.clear();
            enabledHandlers.forEach(handler -> handler.accept(player));
            return;
        }
        // The relay may act on a state that is a tick old; this server decides who is ready.
        if (!ready.test(player)) return;
        VoicechatServerApi api = voicechat.get();
        if (api == null) {
            warn.accept("Web voice for " + player + " is off because Simple Voice Chat has not started");
            return;
        }
        // Null when the player is not on this server.
        VoicechatConnection connection = api.getConnectionOf(player);
        // The mod is connected; Presence reports mod on its next tick, which tells the relay.
        if (connection == null || connection.isInstalled()) return;
        VoiceSession session = new VoiceSession(player, api, api.createAudioSender(connection), positions, binary);
        // SVC refuses a second sender for one player, for example when another plugin already has one.
        if (!api.registerAudioSender(session.sender)) {
            warn.accept("Web voice for " + player + " is off because Simple Voice Chat refused its audio sender"
                    + " (another plugin may already send for this player)");
            return;
        }
        boolean listening = false;
        try {
            session.listener = api.playerAudioListenerBuilder().setPlayer(player).setPacketListener(session::heard).build();
            refresh(session);
            listening = api.registerAudioListener(session.listener);
            if (!listening) throw new IllegalStateException("Simple Voice Chat refused the audio listener");
            announce(session, connection);
        } catch (RuntimeException e) {
            unregister(session, listening);
            warn.accept("Web voice for " + player + " is off because it could not start: " + e);
            return;
        }
        sessions.put(player, session);
        enabledHandlers.forEach(handler -> handler.accept(player));
    }

    void disable(UUID player) {
        VoiceSession session = sessions.remove(player);
        if (session == null) return;
        session.closed = true;
        try {
            unregister(session, true);
        } finally {
            VoicechatConnection connection = session.api.getConnectionOf(player);
            if (connection != null && !connection.isInstalled() && !announceEnd(player, connection)) unannouncedEnds.add(player);
            disabledHandlers.forEach(handler -> handler.accept(player));
        }
    }

    /** Shows mod users that web voice ended, unless someone cannot see the player; then false. */
    private boolean announceEnd(UUID player, VoicechatConnection connection) {
        if (visibility.hiddenFromAnyone(player)) return false;
        // A deafen from the page must not outlive web voice.
        connection.setDisabled(false);
        connection.setConnected(false);
        return true;
    }

    private static void unregister(VoiceSession session, boolean listening) {
        try {
            if (listening) session.api.unregisterAudioListener(session.listener);
            // Ends the stream, because the next session counts its frames from 0 and a page skips frames older than the last it heard.
            session.sender.reset();
        } finally {
            // SVC never clears its sender map, so a leaked sender would block this player until a restart.
            session.api.unregisterAudioSender(session.sender);
        }
    }

    void disableAll() {
        List.copyOf(sessions.keySet()).forEach(this::disable);
    }

    /** The mod connected for this player, so SVC talks to it directly from now on. */
    void onModConnected(UUID player) {
        disable(player);
    }

    void onDeafen(UUID player, boolean on) {
        VoiceSession session = sessions.get(player);
        if (session == null) return;
        session.deafened = on;
        VoicechatConnection connection = session.api.getConnectionOf(player);
        if (connection != null) announce(session, connection);
    }

    /** Whether this player is in voice through the page. Any thread. */
    boolean active(UUID player) {
        return sessions.containsKey(player);
    }

    boolean deafened(UUID player) {
        VoiceSession session = sessions.get(player);
        return session != null && session.deafened;
    }

    /** Any thread. Never throws, so a bad frame cannot hurt the relay connection. */
    void onMic(MicFrame frame) {
        VoiceSession session = sessions.get(frame.player());
        if (session != null) session.mic(frame);
    }

    /** Main thread, every 2 ticks, after {@link Presence#tick} and {@link PositionCache#update}. */
    void tick() {
        List<UUID> stale = new ArrayList<>();
        for (VoiceSession session : sessions.values()) {
            // Mod connected, or left without a quit event; the snapshot lists exactly the online players.
            Pose pose = positions.get(session.player).orElse(null);
            if (pose == null || !ready.test(session.player)) {
                stale.add(session.player);
                continue;
            }
            VoicechatConnection connection = session.api.getConnectionOf(session.player);
            refresh(session);
            // SVC has no connection for a moment while it restarts.
            if (connection != null) announce(session, connection);
            text.accept(pose(session.player, pose));
            sendNames(session);
        }
        stale.forEach(this::disable);
        VoicechatServerApi api = voicechat.get();
        if (api == null) return;
        unannouncedEnds.removeIf(player -> {
            // Null once the player left, which clears SVC's state too.
            VoicechatConnection connection = sessions.containsKey(player) ? null : api.getConnectionOf(player);
            return connection == null || connection.isInstalled() || announceEnd(player, connection);
        });
    }

    /** Names the new player senders; anything left past the message limit waits in the set for the next tick. */
    private void sendNames(VoiceSession session) {
        JsonObject found = new JsonObject();
        for (UUID sender : session.newSenders) {
            if (found.size() == MAX_NAMES_PER_MESSAGE) break;
            session.newSenders.remove(sender);
            // Hidden since they were heard. Not marked as named, so the name follows once they show up and are heard again.
            if (session.named.contains(sender) || session.hidden.contains(sender)) continue;
            String name = names.apply(sender);
            if (name == null) continue;
            found.addProperty(sender.toString(), name);
            session.named.add(sender);
            if (session.named.size() > MAX_NAMED) session.named.remove(session.named.iterator().next());
        }
        if (found.isEmpty()) return;
        JsonObject msg = new JsonObject();
        msg.addProperty("t", "names");
        msg.addProperty("uuid", session.player.toString());
        msg.add("names", found);
        text.accept(msg);
    }

    private void refresh(VoiceSession session) {
        session.mayListen = canListen.test(session.player);
        session.hidden = visibility.hiddenFrom(session.player);
    }

    /** Shows mod users that this player is connected and whether they are deafened. SVC does nothing when neither changed. */
    private void announce(VoiceSession session, VoicechatConnection connection) {
        if (visibility.hiddenFromAnyone(session.player)) return;
        connection.setConnected(true);
        connection.setDisabled(session.deafened);
    }

    private static JsonObject pose(UUID player, Pose pose) {
        JsonObject msg = new JsonObject();
        msg.addProperty("t", "pose");
        msg.addProperty("uuid", player.toString());
        msg.addProperty("x", pose.x());
        msg.addProperty("y", pose.y());
        msg.addProperty("z", pose.z());
        msg.addProperty("yaw", pose.yaw());
        msg.addProperty("pitch", pose.pitch());
        return msg;
    }

    static void withUuid(JsonObject msg, Consumer<UUID> action) {
        if (!(msg.get("uuid") instanceof JsonElement uuid) || !uuid.isJsonPrimitive() || !uuid.getAsJsonPrimitive().isString()) return;
        UUID player;
        try {
            player = UUID.fromString(uuid.getAsString());
        } catch (IllegalArgumentException malformed) {
            return;
        }
        action.accept(player);
    }
}
