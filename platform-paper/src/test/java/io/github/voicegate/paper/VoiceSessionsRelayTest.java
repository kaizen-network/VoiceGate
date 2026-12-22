package io.github.voicegate.paper;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.voicegate.core.MicFrame;
import io.github.voicegate.core.Protocol;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What VoiceSessions does with messages straight off the relay connection. */
class VoiceSessionsRelayTest {
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private final FakeVoicechat svc = new FakeVoicechat();
    private final VoiceSessions.Visibility everyoneVisible = new VoiceSessions.Visibility() {
        @Override public Set<UUID> hiddenFrom(UUID viewer) {
            return Set.of();
        }

        @Override public boolean hiddenFromAnyone(UUID player) {
            return false;
        }
    };
    private final VoiceSessions sessions = new VoiceSessions(() -> svc.api, new PositionCache(), player -> true, player -> true,
            everyoneVisible, player -> null, msg -> { }, frame -> { }, line -> { });
    private final RelayRouter router = new RelayRouter(Runnable::run);

    {
        sessions.listen(router);
    }

    @Test
    void relayMessagesWithBadFieldsAreIgnored() {
        svc.join(STEVE);
        for (String bad : List.of("{\"t\":\"enable\"}", "{\"t\":\"enable\",\"uuid\":5}", "{\"t\":\"enable\",\"uuid\":{}}",
                "{\"t\":\"enable\",\"uuid\":\"not-a-uuid\"}", "{\"t\":\"enable\",\"uuid\":null}")) {
            router.text(JsonParser.parseString(bad).getAsJsonObject());
        }
        assertEquals(0, svc.senderRegistrations);

        router.text(json("enable", STEVE));
        assertEquals(1, svc.senderRegistrations);
        JsonObject deafen = json("deafen", STEVE);
        deafen.addProperty("on", "true");
        router.text(deafen);
        assertFalse(svc.connections.get(STEVE).disabled);
        deafen.addProperty("on", true);
        router.text(deafen);
        assertTrue(svc.connections.get(STEVE).disabled);

        router.binary(ByteBuffer.wrap(new byte[]{Protocol.MIC, 1, 2}));
        router.binary(ByteBuffer.wrap(MicFrame.browserToBackend(STEVE, ByteBuffer.wrap(new byte[]{Protocol.MIC, 0, 9, 9}))));
        assertEquals(List.of("whispering false", "send 2"), svc.senders.get(STEVE).calls);

        router.text(json("disable", STEVE));
        assertFalse(svc.senders.containsKey(STEVE));
    }

    private static JsonObject json(String type, UUID player) {
        JsonObject msg = new JsonObject();
        msg.addProperty("t", type);
        msg.addProperty("uuid", player.toString());
        return msg;
    }
}
