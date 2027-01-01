package io.github.voicegate.relay;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.voicegate.core.Clock;
import io.github.voicegate.core.HeardFrame;
import io.github.voicegate.core.LinkCodes;
import io.github.voicegate.core.MicFrame;
import io.github.voicegate.core.ResumeToken;
import io.github.voicegate.core.Uuids;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Routes control messages and audio between game servers and browser sessions.
 * Not thread-safe: every method must be called from the same thread.
 */
public final class Hub {
    private static final int CLOSE_REPLACED = 4002;
    // A page sends 50 mic frames a second; the burst covers frames bunched up by a network or tab hiccup.
    static final int MIC_PER_SECOND = 60;
    static final int MIC_BURST = 20;
    // Control messages come from taps, so a few a second is plenty.
    static final int CONTROL_PER_SECOND = 10;
    static final int CONTROL_BURST = 10;

    private final LinkCodes codes;
    private final ResumeToken tokens;
    private final Revocations revocations;
    private final Clock clock;
    private final Map<String, BackendLink> backends = new HashMap<>();
    // Kept while the player is on a backend or bound to a session, so the name survives a quit.
    private final Map<UUID, Player> players = new HashMap<>();
    private final Map<String, Session> sessions = new HashMap<>();
    private final Map<UUID, Session> bound = new HashMap<>();
    private long limited;

    public Hub(LinkCodes codes, ResumeToken tokens, Revocations revocations, Clock clock) {
        this.codes = codes;
        this.tokens = tokens;
        this.revocations = revocations;
        this.clock = clock;
    }

    public void onBackendHello(BackendLink link) {
        BackendLink old = backends.put(link.server(), link);
        if (old != null && old != link) {
            leaveAll(old, Set.of());
            old.close(CLOSE_REPLACED);
        }
        link.sendText(msg("welcome").toString());
    }

    public void onBackendClosed(BackendLink link) {
        if (backends.remove(link.server(), link)) leaveAll(link, Set.of());
    }

    public void onBackendText(BackendLink link, JsonObject msg) {
        String t = str(msg, "t");
        if (backends.get(link.server()) != link || t == null) return;
        switch (t) {
            case "presence" -> presence(link, msg);
            case "roster" -> roster(link, msg);
            case "link" -> link(link, msg);
            case "unlink" -> unlink(link, msg);
            case "pose", "vstate", "groupResult", "names" -> toBrowser(link, msg);
            default -> { }
        }
    }

    public void onBackendBinary(BackendLink link, ByteBuffer frame) {
        if (backends.get(link.server()) != link) return;
        byte[] out;
        try {
            out = HeardFrame.stripRecipient(frame);
        } catch (IllegalArgumentException e) {
            return;
        }
        ByteBuffer view = frame.duplicate().order(ByteOrder.BIG_ENDIAN);
        view.get();
        UUID recipient = Uuids.read(view);
        Player p = players.get(recipient);
        Session s = bound.get(recipient);
        if (p != null && p.backend == link && s != null) s.link.sendBinary(out);
    }

    public void onBrowserText(BrowserLink link, JsonObject msg) {
        String t = str(msg, "t");
        Session s = sessions.get(link.id());
        if (s != null && !allow(s.control)) return;
        if (s == null) {
            if ("hello".equals(t)) hello(link, msg);
            return;
        }
        if (t == null) return;
        switch (t) {
            // How a page notices a dead connection, which its browser can take minutes to report.
            case "ping" -> link.sendText(msg("pong").toString());
            case "newCode" -> {
                if (s.player == null) sendCode(s);
            }
            case "unlink" -> {
                // Also voids the token, so a copy of it kept elsewhere cannot rejoin.
                if (s.player != null) revocations.revoke(s.player, clock.nowMillis());
                unbind(s);
                codes.dropSession(link.id());
                // The page closes only after this, because whatever is still waiting when a connection closes is dropped.
                link.sendText(msg("unlinked").toString());
            }
            case "deafen", "group" -> toBackend(s, msg);
            default -> { }
        }
    }

    public void onBrowserBinary(BrowserLink link, ByteBuffer frame) {
        Session s = sessions.get(link.id());
        if (s == null || !allow(s.mic) || s.player == null) return;
        Player p = players.get(s.player);
        if (!p.enabled) return;
        try {
            p.backend.sendBinary(MicFrame.browserToBackend(s.player, frame));
        } catch (IllegalArgumentException ignored) {
            // A malformed frame from a page is dropped; the next one may be fine.
        }
    }

    public void onBrowserClosed(BrowserLink link) {
        Session s = sessions.remove(link.id());
        if (s == null) return;
        unbind(s);
        codes.dropSession(link.id());
    }

    private void presence(BackendLink link, JsonObject msg) {
        UUID uuid = uuid(msg);
        String state = str(msg, "state");
        if (!"gone".equals(state)) {
            arrive(link, uuid, str(msg, "name"), state);
            return;
        }
        // A quit from an older backend can arrive after the join on the new one; only the current backend counts.
        Player p = players.get(uuid);
        if (p != null && p.backend == link) leave(uuid);
    }

    private void roster(BackendLink link, JsonObject msg) {
        Set<UUID> present = new HashSet<>();
        for (JsonElement e : msg.getAsJsonArray("players")) {
            JsonObject entry = e.getAsJsonObject();
            UUID uuid = uuid(entry);
            present.add(uuid);
            arrive(link, uuid, str(entry, "name"), str(entry, "state"));
        }
        leaveAll(link, present);
        // After a relay restart the game server may still run sessions whose page has not come back; it ends them, and a page that resumes later sends enable again.
        for (UUID uuid : present) {
            if (!bound.containsKey(uuid) && "ready".equals(players.get(uuid).state)) send(link, "disable", uuid);
        }
    }

    private void link(BackendLink link, JsonObject msg) {
        UUID uuid = uuid(msg);
        Player p = players.get(uuid);
        Session s = null;
        String reason;
        // Checked before redeeming, so a player this game server has not reported yet does not use up the code or a failure slot.
        if (p == null || p.backend != link) {
            reason = "unavailable";
        } else {
            switch (codes.redeem(uuid, str(msg, "code"))) {
                case LinkCodes.Result.Fail fail -> reason = fail.reason();
                case LinkCodes.Result.Ok ok -> {
                    s = sessions.get(ok.sessionId());
                    reason = s == null ? "wrong" : null;
                }
            }
        }
        JsonObject reply = msg("linkResult");
        reply.addProperty("uuid", uuid.toString());
        reply.addProperty("ok", reason == null);
        if (reason != null) reply.addProperty("reason", reason);
        link.sendText(reply.toString());
        if (s != null) {
            // A fresh link voids older tokens, so a player whose token leaked can cut it off by linking again in game.
            revocations.revoke(uuid, clock.nowMillis() - 1);
            bind(s, uuid, tokens.issue(uuid));
        }
    }

    /** The player's own way to cut off a page, for one who typed a code from someone else's screen. */
    private void unlink(BackendLink link, JsonObject msg) {
        UUID uuid = uuid(msg);
        Player p = players.get(uuid);
        if (p == null || p.backend != link) return;
        revocations.revoke(uuid, clock.nowMillis());
        Session s = bound.get(uuid);
        if (s != null) {
            unbind(s);
            sendCode(s);
        }
        send(link, "unlinked", uuid);
    }

    private void hello(BrowserLink link, JsonObject msg) {
        Session s = new Session(link,
                new Session.Bucket(MIC_PER_SECOND, MIC_BURST, clock.nowMillis()),
                new Session.Bucket(CONTROL_PER_SECOND, CONTROL_BURST, clock.nowMillis()));
        sessions.put(link.id(), s);
        String token = str(msg, "token");
        Optional<ResumeToken.Claim> claim = tokens.verify(token);
        if (claim.isEmpty() || revocations.isRevoked(claim.get().player(), claim.get().issuedAt())) {
            sendCode(s);
            return;
        }
        bind(s, claim.get().player(), token);
    }

    private void sendCode(Session s) {
        JsonObject out = msg("code");
        out.addProperty("code", codes.create(s.link.id()));
        out.addProperty("expiresAt", clock.nowMillis() + LinkCodes.TTL_MILLIS);
        s.link.sendText(out.toString());
    }

    private void arrive(BackendLink link, UUID uuid, String name, String state) {
        Player p = players.computeIfAbsent(uuid, k -> new Player());
        if (p.backend != link || !"ready".equals(state)) p.enabled = false;
        p.backend = link;
        p.name = name;
        p.state = state;
        Session s = bound.get(uuid);
        if (s == null) return;
        syncBackend(uuid, p);
        sendStatus(s);
    }

    private void leave(UUID uuid) {
        Player p = players.get(uuid);
        p.backend = null;
        p.state = null;
        p.enabled = false;
        Session s = bound.get(uuid);
        if (s == null) players.remove(uuid);
        else sendStatus(s);
    }

    /** Every player routed to the backend and not in {@code keep} has left it. */
    private void leaveAll(BackendLink link, Set<UUID> keep) {
        players.entrySet().stream()
                .filter(e -> e.getValue().backend == link && !keep.contains(e.getKey()))
                .map(Map.Entry::getKey)
                .toList()
                .forEach(this::leave);
    }

    private void bind(Session s, UUID uuid, String token) {
        Session old = bound.put(uuid, s);
        if (old != null && old != s) {
            old.player = null;
            old.link.sendText(status("replaced", null).toString());
            old.link.close(CLOSE_REPLACED);
        }
        s.player = uuid;
        Player p = players.computeIfAbsent(uuid, k -> new Player());
        JsonObject linked = msg("linked");
        linked.addProperty("uuid", uuid.toString());
        linked.addProperty("name", p.name);
        linked.addProperty("token", token);
        s.link.sendText(linked.toString());
        sendStatus(s);
        if (p.backend != null) syncBackend(uuid, p);
    }

    private void unbind(Session s) {
        UUID uuid = s.player;
        if (uuid == null) return;
        s.player = null;
        bound.remove(uuid, s);
        Player p = players.get(uuid);
        if (p.backend == null) {
            players.remove(uuid);
            return;
        }
        p.enabled = false;
        send(p.backend, "disable", uuid);
    }

    /** Tells the current backend whether a bound player's browser audio is on. */
    private void syncBackend(UUID uuid, Player p) {
        if ("ready".equals(p.state)) {
            p.enabled = true;
            send(p.backend, "enable", uuid);
        } else {
            // Mod connected: the backend ends the session too, so neither side keeps audio open.
            p.enabled = false;
            send(p.backend, "disable", uuid);
        }
    }

    private void sendStatus(Session s) {
        Player p = players.get(s.player);
        boolean online = p.backend != null;
        JsonObject out = status(online ? p.state : "waiting", online ? p.backend.server() : null);
        // Also here because linked carries no name when a token resumes while the player is offline.
        out.addProperty("name", p.name);
        s.link.sendText(out.toString());
    }

    private void toBackend(Session s, JsonObject msg) {
        if (s.player == null) return;
        BackendLink backend = players.get(s.player).backend;
        if (backend == null) return;
        JsonObject out = msg.deepCopy();
        // Overwrites any uuid the page sent, so a browser can only act for its own player.
        out.addProperty("uuid", s.player.toString());
        backend.sendText(out.toString());
    }

    private void toBrowser(BackendLink link, JsonObject msg) {
        UUID uuid = uuid(msg);
        Player p = players.get(uuid);
        Session s = bound.get(uuid);
        if (p == null || p.backend != link || s == null) return;
        JsonObject out = msg.deepCopy();
        out.remove("uuid");
        s.link.sendText(out.toString());
    }

    private static JsonObject status(String state, String server) {
        JsonObject out = msg("status");
        out.addProperty("state", state);
        out.addProperty("server", server);
        return out;
    }

    private boolean allow(Session.Bucket bucket) {
        if (bucket.take(clock.nowMillis())) return true;
        limited++;
        return false;
    }

    /** Browser messages dropped by the rate limits since the last call. */
    long takeLimited() {
        long n = limited;
        limited = 0;
        return n;
    }

    private static void send(BackendLink link, String t, UUID uuid) {
        JsonObject out = msg(t);
        out.addProperty("uuid", uuid.toString());
        link.sendText(out.toString());
    }

    private static JsonObject msg(String t) {
        JsonObject out = new JsonObject();
        out.addProperty("t", t);
        return out;
    }

    /** The field if it is a JSON string, else null, so a page sending odd types cannot throw here. */
    static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
    }

    private static UUID uuid(JsonObject o) {
        return UUID.fromString(o.get("uuid").getAsString());
    }
}
