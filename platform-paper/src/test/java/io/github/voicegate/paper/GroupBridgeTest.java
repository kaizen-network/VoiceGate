package io.github.voicegate.paper;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.maxhenkel.voicechat.api.Group;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GroupBridgeTest extends GroupBridgeHarness {
    @Test
    void joinWithoutPermissionRefused() {
        FakeVoicechat.Connection steve = enabled(STEVE);
        FakeGroup open = svc.addGroup("Builders", null, false, Group.Type.OPEN);
        noGroups.add(STEVE);
        assertRefused("permission", join(STEVE, open.id(), null));
        assertRefused("permission", op(STEVE, "create", Map.of("name", "Mine")));
        assertNull(steve.group);

        // Groups switched off in SVC's config apply to web players too.
        noGroups.clear();
        svc.groupsEnabled = false;
        assertRefused("permission", join(STEVE, open.id(), null));
        assertRefused("permission", op(STEVE, "create", Map.of("name", "Mine")));
        assertNull(steve.group);
        assertEquals(0, vstates().get(0).getAsJsonArray("groups").size());
    }

    @Test
    void wrongPasswordRefused() {
        enabled(ALEX);
        FakeVoicechat.Connection steve = enabled(STEVE);
        Group group = created(ALEX, "Cave", "sesame", "normal");
        assertRefused("password", join(STEVE, group.getId(), "sesam"));
        assertRefused("password", join(STEVE, group.getId(), null));
        assertNull(steve.group);
    }

    @Test
    void joinOpenGroupWithoutPassword() {
        FakeVoicechat.Connection steve = enabled(STEVE);
        FakeGroup open = svc.addGroup("Builders", null, false, Group.Type.OPEN);
        assertOk(join(STEVE, open.id(), null));
        assertSame(open, steve.group);
    }

    @Test
    void leaveSetsNull() {
        FakeVoicechat.Connection steve = enabled(STEVE);
        FakeGroup open = svc.addGroup("Builders", null, false, Group.Type.OPEN);
        assertOk(join(STEVE, open.id(), null));
        // Leaving needs no permission, so nobody gets stuck in a group.
        noGroups.add(STEVE);
        assertOk(op(STEVE, "leave", Map.of()));
        assertNull(steve.group);
    }

    @Test
    void createJoinsCreator() {
        FakeVoicechat.Connection steve = enabled(STEVE);
        assertOk(op(STEVE, "create", Map.of("name", "  Miners  ", "type", "isolated")));
        FakeGroup group = (FakeGroup) steve.group;
        assertEquals("Miners", group.name());
        assertSame(Group.Type.ISOLATED, group.type());
        assertNull(group.password());
        assertFalse(group.persistent());
        assertFalse(group.hidden());
        assertTrue(svc.groups.containsValue(group));

        // The type defaults to normal.
        assertOk(op(STEVE, "create", Map.of("name", "Farm")));
        assertSame(Group.Type.NORMAL, ((FakeGroup) steve.group).type());

        // Another plugin cancelled it, so the creator is not in it.
        svc.cancelGroupChanges = true;
        assertRefused("unknown", op(STEVE, "create", Map.of("name", "Late", "password", "sesame")));
        assertEquals("Farm", steve.group.getName());
    }

    @Test
    void vstateListsGroupsWithoutPasswords() {
        enabled(ALEX);
        enabled(STEVE);
        Group mine = created(STEVE, "Cave", "made-here-secret", "open");
        FakeGroup foreign = svc.addGroup("Vault", "other-secret", false, Group.Type.ISOLATED);
        svc.addGroup("Staff", "hidden-secret", true, Group.Type.NORMAL);
        deafened.add(STEVE);

        List<JsonObject> states = vstates();
        assertEquals(2, states.size());
        JsonObject state = states.stream().filter(s -> s.get("uuid").getAsString().equals(STEVE.toString())).findFirst().orElseThrow();
        assertTrue(state.get("disabled").getAsBoolean());
        assertEquals(mine.getId().toString(), state.getAsJsonObject("group").get("id").getAsString());
        assertEquals("Cave", state.getAsJsonObject("group").get("name").getAsString());
        assertEquals(JsonParser.parseString("[{\"id\":\"" + mine.getId() + "\",\"name\":\"Cave\",\"type\":\"open\",\"password\":true,\"joinable\":true,\"members\":1},"
                + "{\"id\":\"" + foreign.id() + "\",\"name\":\"Vault\",\"type\":\"isolated\",\"password\":true,\"joinable\":false,\"members\":0}]"), state.get("groups"));
        assertTrue(states.stream().filter(s -> s.get("uuid").getAsString().equals(ALEX.toString())).findFirst().orElseThrow()
                .get("group").isJsonNull());
        for (JsonObject s : states) {
            for (String secret : List.of("made-here-secret", "other-secret", "hidden-secret")) assertFalse(s.toString().contains(secret));
        }
    }

    @Test
    void joinForeignPasswordGroupRefused() {
        FakeVoicechat.Connection steve = enabled(STEVE);
        // The API cannot read its password, so even the right one is refused.
        FakeGroup foreign = svc.addGroup("Vault", "sesame", false, Group.Type.NORMAL);
        assertRefused("password", join(STEVE, foreign.id(), "sesame"));
        assertNull(steve.group);
    }

    @Test
    void createdPasswordGroupJoinableWithRightPassword() {
        enabled(ALEX);
        FakeVoicechat.Connection steve = enabled(STEVE);
        Group group = created(ALEX, "Cave", "  sesame  ", "normal");
        assertOk(join(STEVE, group.getId(), "sesame"));
        assertEquals(group.getId(), steve.group.getId());

        // Once SVC removes it the password is forgotten, so a group that reappears under that id is locked.
        assertOk(op(STEVE, "leave", Map.of()));
        bridge.onGroupRemoved(group.getId());
        assertRefused("password", join(STEVE, group.getId(), "sesame"));
    }

    @Test
    void hiddenGroupsNotListedOrJoinable() {
        FakeVoicechat.Connection steve = enabled(STEVE);
        FakeGroup hidden = svc.addGroup("Staff", null, true, Group.Type.NORMAL);
        assertRefused("unknown", join(STEVE, hidden.id(), null));
        assertNull(steve.group);
        assertEquals(0, vstates().get(0).getAsJsonArray("groups").size());
    }

    @Test
    void invalidFieldsAnswerUnknown() {
        FakeVoicechat.Connection steve = enabled(STEVE);
        FakeGroup open = svc.addGroup("Builders", null, false, Group.Type.OPEN);
        assertRefused("unknown", op(STEVE, null, Map.of()));
        assertRefused("unknown", op(STEVE, "kick", Map.of()));
        assertRefused("unknown", op(STEVE, "join", Map.of()));
        assertRefused("unknown", op(STEVE, "join", Map.of("id", "not-a-uuid")));
        assertRefused("unknown", op(STEVE, "join", Map.of("id", 5)));
        assertRefused("unknown", op(STEVE, "join", Map.of("id", UUID.randomUUID().toString())));
        assertRefused("unknown", op(STEVE, "join", Map.of("id", open.id().toString(), "password", "x".repeat(25))));
        assertRefused("unknown", op(STEVE, "create", Map.of()));
        assertRefused("unknown", op(STEVE, "create", Map.of("name", "   ")));
        // SVC would cut a longer name to 16, so the page would show a different name than the player typed.
        assertRefused("unknown", op(STEVE, "create", Map.of("name", "x".repeat(17))));
        assertRefused("unknown", op(STEVE, "create", Map.of("name", 7)));
        assertRefused("unknown", op(STEVE, "create", Map.of("name", "Bad\u0007Name")));
        assertRefused("unknown", op(STEVE, "create", Map.of("name", "Tab\tName")));
        assertRefused("unknown", op(STEVE, "create", Map.of("name", "Mine", "type", "secret")));
        assertRefused("unknown", op(STEVE, "create", Map.of("name", "Mine", "password", "x".repeat(25))));
        assertRefused("unknown", op(STEVE, "create", Map.of("name", "Mine", "password", "pa\u0000ss")));
        assertRefused("unknown", op(STEVE, "create", Map.of("name", "Mine", "password", true)));
        assertNull(steve.group);
        assertEquals(Set.of(open.id()), svc.groups.keySet());

        // Unknown answers are not wrong passwords or created groups, so they count towards neither limit.
        assertOk(join(STEVE, open.id(), null));
        assertOk(op(STEVE, "create", Map.of("name", "x".repeat(16), "password", "y".repeat(24))));

        // Players without a web session on this server, or a bad uuid, get no answer at all.
        svc.join(ALEX);
        assertNull(op(ALEX, "join", Map.of("id", open.id().toString())));
        assertNull(svc.connections.get(ALEX).group);
        JsonObject noUuid = JsonParser.parseString("{\"t\":\"group\",\"op\":\"leave\",\"uuid\":\"nope\"}").getAsJsonObject();
        sent.clear();
        router.text(noUuid);
        assertTrue(sent.isEmpty());
    }

    @Test
    void vstateCoalescedPerTick() {
        enabled(STEVE);
        enabled(ALEX);
        assertEquals(2, vstates().size());
        assertEquals(0, vstates().size());

        bridge.onGroupsChanged();
        bridge.onGroupsChanged();
        bridge.onGroupsChanged();
        assertEquals(2, vstates().size());
        assertEquals(0, vstates().size());

        // A web player whose session ended gets nothing more.
        bridge.disabled(ALEX);
        bridge.onGroupsChanged();
        List<JsonObject> states = vstates();
        assertEquals(1, states.size());
        assertEquals(STEVE.toString(), states.get(0).get("uuid").getAsString());

        // After a relay reconnect the page needs its state again.
        router.welcome();
        assertEquals(1, vstates().size());
    }

    @Test
    void createLeavesPreviousGroupFirst() {
        FakeVoicechat.Connection steve = enabled(STEVE);
        Group cave = created(STEVE, "Cave", "", "normal");
        // SVC only removes empty groups when someone leaves, so without leaving first Cave would stay behind.
        Group farm = created(STEVE, "Farm", "", "normal");
        assertEquals(Set.of(farm.getId()), svc.groups.keySet());
        assertFalse(svc.groups.containsKey(cave.getId()));

        FakeGroup open = svc.addGroup("Builders", null, false, Group.Type.OPEN);
        assertOk(join(STEVE, open.id(), null));
        assertEquals(Set.of(open.id()), svc.groups.keySet());
        assertSame(open, steve.group);
    }

    @Test
    void vstateListsAtMostHundredGroups() {
        enabled(STEVE);
        enabled(ALEX);
        FakeVoicechat.Connection other = svc.join(UUID.fromString("00000000-0000-0000-0000-000000000003"));
        List<FakeGroup> all = new ArrayList<>();
        for (int i = 0; i < 120; i++) all.add(svc.addGroup(String.format("g%03d", i), null, false, Group.Type.NORMAL));
        assertOk(join(STEVE, all.get(119).id(), null));
        assertOk(join(ALEX, all.get(119).id(), null));
        other.setGroup(all.get(110));

        // Fullest first, then by name.
        List<String> names = vstates().get(0).getAsJsonArray("groups").asList().stream()
                .map(g -> g.getAsJsonObject().get("name").getAsString()).toList();
        assertEquals(100, names.size());
        assertEquals(List.of("g119", "g110", "g000", "g001"), names.subList(0, 4));
        assertEquals("g097", names.get(99));
    }
}
