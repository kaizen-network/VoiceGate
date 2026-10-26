package io.github.voicegate.paper;

import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** SVC grants these to everyone unless a permissions plugin denies them; a plain name check would make them op-only. */
class PermissionsTest {
    @Test void listenIsGrantedByDefault() {
        assertDefaultTrue("voicechat.listen", VoiceSessions.LISTEN_PERMISSION);
    }

    @Test void groupsIsGrantedByDefault() {
        assertDefaultTrue("voicechat.groups", GroupBridge.GROUPS_PERMISSION);
    }

    private static void assertDefaultTrue(String name, Permission permission) {
        assertEquals(name, permission.getName());
        assertEquals(PermissionDefault.TRUE, permission.getDefault());
    }
}
