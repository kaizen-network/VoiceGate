package io.github.voicegate.paper;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import de.maxhenkel.voicechat.api.Group;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A GroupBridge wired to fakes, with helpers to send page ops and read what goes to the relay. */
abstract class GroupBridgeHarness {
    static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-000000000002");
    static final Gson GSON = new Gson();

    final FakeVoicechat svc = new FakeVoicechat();
    final Set<UUID> noGroups = new HashSet<>();
    final Set<UUID> deafened = new HashSet<>();
    long now = 1_000_000;
    final List<JsonObject> sent = new ArrayList<>();
    final GroupBridge bridge = new GroupBridge(() -> svc.api, svc.connections::keySet, player -> !noGroups.contains(player),
            deafened::contains, () -> now, sent::add);
    final RelayRouter router = new RelayRouter(Runnable::run);

    {
        bridge.listen(router);
    }

    FakeVoicechat.Connection enabled(UUID player) {
        FakeVoicechat.Connection c = svc.join(player);
        bridge.enabled(player);
        return c;
    }

    /** Sends a group op from the page and returns the answer, or null if there was none. */
    JsonObject op(UUID player, String op, Map<String, Object> fields) {
        JsonObject msg = new JsonObject();
        msg.addProperty("t", "group");
        msg.addProperty("uuid", player.toString());
        if (op != null) msg.addProperty("op", op);
        fields.forEach((key, value) -> msg.add(key, GSON.toJsonTree(value)));
        sent.clear();
        router.text(msg);
        List<JsonObject> results = sent.stream().filter(m -> m.get("t").getAsString().equals("groupResult")).toList();
        if (results.isEmpty()) return null;
        assertEquals(1, results.size());
        assertEquals(player.toString(), results.get(0).get("uuid").getAsString());
        return results.get(0);
    }

    JsonObject join(UUID player, UUID group, String password) {
        return password == null ? op(player, "join", Map.of("id", group.toString()))
                : op(player, "join", Map.of("id", group.toString(), "password", password));
    }

    Group created(UUID player, String name, String password, String type) {
        assertOk(op(player, "create", Map.of("name", name, "password", password, "type", type)));
        return svc.connections.get(player).group;
    }

    static void assertOk(JsonObject result) {
        assertTrue(result.get("ok").getAsBoolean(), String.valueOf(result));
        assertFalse(result.has("reason"));
    }

    static void assertRefused(String reason, JsonObject result) {
        assertFalse(result.get("ok").getAsBoolean(), String.valueOf(result));
        assertEquals(reason, result.get("reason").getAsString());
    }

    List<JsonObject> vstates() {
        sent.clear();
        bridge.tick();
        return sent.stream().filter(m -> m.get("t").getAsString().equals("vstate")).toList();
    }
}
