package io.github.voicegate.paper;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Tells the relay which players are on this server and whether they may use web voice. Main thread only.
 * Players are first reported by {@link #tick()}, not from the join event.
 */
final class Presence {
    /** What the server knows about its players right now. Called on the main thread. */
    interface StateSource {
        /** Online players by UUID, with their names. */
        Map<UUID, String> online();

        /** True if the player has the voice chat mod connected. */
        boolean modInstalled(UUID player);
    }

    private record Reported(String name, String state) { }

    private final StateSource source;
    private final Consumer<JsonObject> out;
    private final Map<UUID, Reported> reported = new LinkedHashMap<>();

    Presence(StateSource source, Consumer<JsonObject> out) {
        this.source = source;
        this.out = out;
    }

    void tick() {
        Set<UUID> gone = new HashSet<>(reported.keySet());
        for (Map.Entry<UUID, String> player : source.online().entrySet()) {
            UUID uuid = player.getKey();
            gone.remove(uuid);
            String state = source.modInstalled(uuid) ? "mod" : "ready";
            Reported now = new Reported(player.getValue(), state);
            if (!now.equals(reported.put(uuid, now))) out.accept(message("presence", uuid, now));
        }
        // In case a quit event never reached us, so the roster cannot keep a player who left.
        for (UUID uuid : gone) quit(uuid);
    }

    /** True only while the last state reported for the player is ready, so voice fails closed for mod and gone. */
    boolean ready(UUID player) {
        return "ready".equals(state(player));
    }

    /** The last state reported for the player (ready or mod), or null before the first report. */
    String state(UUID player) {
        Reported last = reported.get(player);
        return last == null ? null : last.state();
    }

    /** Called from the quit event. Computes nothing about the player, so the relay gets exactly one gone. */
    void quit(UUID player) {
        Reported last = reported.remove(player);
        if (last != null) out.accept(message("presence", player, new Reported(last.name(), "gone")));
    }

    /** The full list, so the relay can rebuild its routing after a reconnect. */
    void sendRoster() {
        JsonArray players = new JsonArray();
        reported.forEach((uuid, r) -> players.add(message(null, uuid, r)));
        JsonObject roster = new JsonObject();
        roster.addProperty("t", "roster");
        roster.add("players", players);
        out.accept(roster);
    }

    private static JsonObject message(String type, UUID uuid, Reported r) {
        JsonObject msg = new JsonObject();
        if (type != null) msg.addProperty("t", type);
        msg.addProperty("uuid", uuid.toString());
        msg.addProperty("name", r.name());
        msg.addProperty("state", r.state());
        return msg;
    }
}
