package io.github.voicegate.paper;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PresenceTest {
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private static final class FakeSource implements Presence.StateSource {
        final Map<UUID, String> online = new LinkedHashMap<>();
        final Set<UUID> mod = new HashSet<>();
        final List<UUID> asked = new ArrayList<>();

        @Override public Map<UUID, String> online() {
            return online;
        }

        @Override public boolean modInstalled(UUID player) {
            asked.add(player);
            return mod.contains(player);
        }
    }

    private final FakeSource source = new FakeSource();
    private final List<JsonObject> sent = new ArrayList<>();

    private Presence presence() {
        return new Presence(source, sent::add);
    }

    private static JsonObject presence(UUID uuid, String name, String state) {
        JsonObject msg = new JsonObject();
        msg.addProperty("t", "presence");
        msg.addProperty("uuid", uuid.toString());
        msg.addProperty("name", name);
        msg.addProperty("state", state);
        return msg;
    }

    @Test
    void readyOnlyWhileLastReportedReady() {
        Presence p = presence();
        source.online.put(STEVE, "Steve");
        assertFalse(p.ready(STEVE), "not before the first report");
        p.tick();
        assertTrue(p.ready(STEVE));
        source.mod.add(STEVE);
        p.tick();
        assertFalse(p.ready(STEVE));
        source.mod.remove(STEVE);
        p.tick();
        assertTrue(p.ready(STEVE));
        p.quit(STEVE);
        assertFalse(p.ready(STEVE));
    }

    @Test
    void modToReadySendsOnePresenceReady() {
        Presence p = presence();
        source.online.put(STEVE, "Steve");
        source.mod.add(STEVE);
        p.tick();
        assertEquals(List.of(presence(STEVE, "Steve", "mod")), sent);
        sent.clear();
        source.mod.remove(STEVE);
        p.tick();
        p.tick();
        assertEquals(List.of(presence(STEVE, "Steve", "ready")), sent);
    }

    @Test
    void readyToModSendsPresenceMod() {
        Presence p = presence();
        source.online.put(STEVE, "Steve");
        p.tick();
        sent.clear();
        source.mod.add(STEVE);
        p.tick();
        assertEquals(List.of(presence(STEVE, "Steve", "mod")), sent);
    }

    @Test
    void unchangedStateSendsNothing() {
        Presence p = presence();
        source.online.put(STEVE, "Steve");
        p.tick();
        sent.clear();
        p.tick();
        p.tick();
        assertEquals(List.of(), sent);
    }

    @Test
    void quitSendsOnlyGone() {
        Presence p = presence();
        source.online.put(STEVE, "Steve");
        p.tick();
        sent.clear();
        source.asked.clear();
        // Whatever the player looks like while quitting, only gone goes out.
        source.mod.add(STEVE);
        p.quit(STEVE);
        source.online.remove(STEVE);
        p.tick();
        assertEquals(List.of(presence(STEVE, "Steve", "gone")), sent);
        assertEquals(List.of(), source.asked);
    }

    @Test
    void quitBeforeFirstReportSendsNothing() {
        Presence p = presence();
        source.online.put(STEVE, "Steve");
        p.quit(STEVE);
        source.online.remove(STEVE);
        p.tick();
        assertEquals(List.of(), sent);
    }

    @Test
    void rosterListsEveryReportedPlayerOnly() {
        Presence p = presence();
        source.online.put(STEVE, "Steve");
        source.online.put(ALEX, "Alex");
        source.mod.add(ALEX);
        p.tick();
        source.online.put(UUID.fromString("00000000-0000-0000-0000-000000000003"), "Sunny");
        sent.clear();
        p.sendRoster();
        JsonObject roster = new JsonObject();
        roster.addProperty("t", "roster");
        JsonArray players = new JsonArray();
        for (JsonObject m : List.of(presence(STEVE, "Steve", "ready"), presence(ALEX, "Alex", "mod"))) {
            m.remove("t");
            players.add(m);
        }
        roster.add("players", players);
        assertEquals(List.of(roster), sent);
    }
}
