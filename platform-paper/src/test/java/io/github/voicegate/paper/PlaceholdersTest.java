package io.github.voicegate.paper;

import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PlaceholdersTest {
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private final Placeholders placeholders = new Placeholders("1.0.0", Set.of(STEVE)::contains);

    private static OfflinePlayer player(UUID uuid) {
        return (OfflinePlayer) Proxy.newProxyInstance(PlaceholdersTest.class.getClassLoader(), new Class<?>[] {OfflinePlayer.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getUniqueId")) return uuid;
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    @Test
    void connectedIsTrueOnlyForPlayersOnTheVoicePage() {
        assertEquals("voicegate", placeholders.getIdentifier());
        assertEquals("true", placeholders.onRequest(player(STEVE), "connected"));
        assertEquals("true", placeholders.onRequest(player(STEVE), "CONNECTED"), "Simple Voice Chat's own placeholders ignore case too");
        assertEquals("false", placeholders.onRequest(player(ALEX), "connected"));
        assertEquals("false", placeholders.onRequest(null, "connected"), "PlaceholderAPI passes null when there is no player");
    }

    @Test
    void anUnknownNameIsLeftAsTyped() {
        assertNull(placeholders.onRequest(player(STEVE), "nope"));
    }
}
