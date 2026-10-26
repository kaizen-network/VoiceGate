package io.github.voicegate.paper;

import de.maxhenkel.voicechat.api.Group;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The per-player limits on wrong passwords and created groups. */
class GroupBridgeLimitsTest extends GroupBridgeHarness {
    @Test
    void sixthWrongPasswordLimited() {
        enabled(ALEX);
        FakeVoicechat.Connection steve = enabled(STEVE);
        Group group = created(ALEX, "Cave", "sesame", "normal");
        for (int i = 0; i < 5; i++) {
            now += 1_000;
            assertRefused("password", join(STEVE, group.getId(), "guess" + i));
        }
        assertRefused("limited", join(STEVE, group.getId(), "sesame"));
        assertNull(steve.group);

        // A rolling minute: once the first failure is a minute old, one more try is allowed.
        now += 56_000;
        assertOk(join(STEVE, group.getId(), "sesame"));
        assertEquals(group.getId(), steve.group.getId());
    }

    @Test
    void failedJoinLimitSurvivesSessionRestart() {
        enabled(ALEX);
        FakeVoicechat.Connection steve = enabled(STEVE);
        Group group = created(ALEX, "Cave", "sesame", "normal");
        for (int i = 0; i < 5; i++) assertRefused("password", join(STEVE, group.getId(), "guess" + i));

        // Reloading the page ends and restarts the session.
        bridge.disabled(STEVE);
        bridge.enabled(STEVE);
        assertRefused("limited", join(STEVE, group.getId(), "sesame"));

        // Leaving the server forgets it.
        bridge.disabled(STEVE);
        bridge.quit(STEVE);
        bridge.enabled(STEVE);
        assertOk(join(STEVE, group.getId(), "sesame"));
        assertEquals(group.getId(), steve.group.getId());
    }

    @Test
    void createLimitedAfterThreePerMinute() {
        enabled(STEVE);
        for (String name : List.of("One", "Two", "Three")) {
            now += 1_000;
            assertOk(op(STEVE, "create", Map.of("name", name)));
        }
        bridge.disabled(STEVE);
        bridge.enabled(STEVE);
        assertRefused("limited", op(STEVE, "create", Map.of("name", "Four")));
        assertEquals("Three", svc.connections.get(STEVE).group.getName());

        now += 58_000;
        assertOk(op(STEVE, "create", Map.of("name", "Four")));
    }
}
