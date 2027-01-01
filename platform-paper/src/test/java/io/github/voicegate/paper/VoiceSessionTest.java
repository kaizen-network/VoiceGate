package io.github.voicegate.paper;

import com.google.gson.JsonObject;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.packets.EntitySoundPacket;
import de.maxhenkel.voicechat.api.packets.LocationalSoundPacket;
import de.maxhenkel.voicechat.api.packets.SoundPacket;
import de.maxhenkel.voicechat.api.packets.StaticSoundPacket;
import io.github.voicegate.core.HeardFrame;
import io.github.voicegate.core.MicFrame;
import io.github.voicegate.core.Protocol;
import io.github.voicegate.paper.PositionCache.Pose;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VoiceSessionTest {
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID CHANNEL = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final byte[] OPUS = {1, 2, 3};

    private final FakeVoicechat svc = new FakeVoicechat();
    private VoicechatServerApi api = svc.api;
    private final PositionCache positions = new PositionCache();
    private final Set<UUID> notReady = new HashSet<>();
    private final Set<UUID> noListen = new HashSet<>();
    private final List<JsonObject> text = new ArrayList<>();
    private final List<byte[]> binary = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();
    private final List<String> events = new ArrayList<>();
    private final Map<UUID, String> online = new HashMap<>(Map.of(STEVE, "Steve", ALEX, "Alex"));
    /** By viewer, the players they cannot see. */
    private final Map<UUID, Set<UUID>> hidden = new HashMap<>();
    private final VoiceSessions.Visibility visibility = new VoiceSessions.Visibility() {
        @Override public Set<UUID> hiddenFrom(UUID viewer) {
            return hidden.getOrDefault(viewer, Set.of());
        }

        @Override public boolean hiddenFromAnyone(UUID player) {
            return hidden.values().stream().anyMatch(set -> set.contains(player));
        }
    };
    private final VoiceSessions sessions = new VoiceSessions(() -> api, positions, player -> !notReady.contains(player),
            player -> !noListen.contains(player), visibility, online::get, text::add, binary::add, warnings::add);

    {
        sessions.onEnabled(player -> events.add("enabled " + player));
        sessions.onDisabled(player -> events.add("disabled " + player));
    }

    private FakeVoicechat.Connection enabledSteve() {
        FakeVoicechat.Connection c = svc.join(STEVE);
        positions.update(Map.of(STEVE, new Pose(1, 2, 3, 4, 5, "world")));
        sessions.enable(STEVE);
        return c;
    }

    private static MicFrame mic(boolean whisper, boolean end, byte[] opus) {
        return new MicFrame(STEVE, whisper, end, opus);
    }

    private HeardFrame onlyHeard() {
        assertEquals(1, binary.size());
        return HeardFrame.decodeFromBackend(ByteBuffer.wrap(binary.get(0)));
    }

    private static StaticSoundPacket staticPacket(byte[] opus) {
        return staticFrom(ALEX, opus);
    }

    private static StaticSoundPacket staticFrom(UUID sender, byte[] opus) {
        return FakeVoicechat.packet(StaticSoundPacket.class, CHANNEL, sender, 7, opus, Map.of());
    }

    private List<JsonObject> names() {
        return text.stream().filter(msg -> msg.get("t").getAsString().equals("names")).toList();
    }

    private static JsonObject namesMsg(UUID recipient, Map<UUID, String> names) {
        JsonObject msg = new JsonObject();
        msg.addProperty("t", "names");
        msg.addProperty("uuid", recipient.toString());
        JsonObject map = new JsonObject();
        names.forEach((uuid, name) -> map.addProperty(uuid.toString(), name));
        msg.add("names", map);
        return msg;
    }

    @Test
    void enableRegistersListenerSenderAndConnected() {
        FakeVoicechat.Connection c = enabledSteve();
        assertTrue(svc.senders.containsKey(STEVE));
        assertTrue(svc.listeners.containsKey(STEVE));
        assertTrue(c.connected);
        assertEquals(List.of("enabled " + STEVE), events);
    }

    @Test
    void activeFromEnableToDisable() {
        svc.join(STEVE);
        assertFalse(sessions.active(STEVE));
        enabledSteve();
        assertTrue(sessions.active(STEVE));
        assertFalse(sessions.active(ALEX));
        sessions.disable(STEVE);
        assertFalse(sessions.active(STEVE));
    }

    @Test
    void enableTwiceRegistersOnce() {
        enabledSteve();
        sessions.enable(STEVE);
        assertEquals(1, svc.senderAttempts, "SVC would refuse a second sender anyway, but it must not even be tried");
        assertEquals(1, svc.listenerRegistrations);
        assertEquals(List.of("enabled " + STEVE, "enabled " + STEVE), events, "a page that took over needs the current state too");
    }

    @Test
    void refusesWhenModInstalled() {
        svc.join(STEVE).installed = true;
        sessions.enable(STEVE);
        assertEquals(0, svc.senderRegistrations);
        assertEquals(0, svc.listenerRegistrations);
        assertFalse(svc.connections.get(STEVE).connected);
        assertEquals(List.of(), events);
    }

    @Test
    void enableIsIgnoredOfflineWithoutVoicechatOrWhenTheSenderIsTaken() {
        sessions.enable(STEVE);
        svc.join(STEVE);
        api = null;
        sessions.enable(STEVE);
        assertEquals(List.of("Web voice for " + STEVE + " is off because Simple Voice Chat has not started"), warnings);
        api = svc.api;
        svc.refuseSenders = true;
        sessions.enable(STEVE);
        assertEquals("Web voice for " + STEVE + " is off because Simple Voice Chat refused its audio sender"
                + " (another plugin may already send for this player)", warnings.get(1));
        assertEquals(0, svc.listenerRegistrations);
        assertFalse(svc.connections.get(STEVE).connected);
        assertEquals(List.of(), events);
    }

    @Test
    void enableRefusedWhileNotReady() {
        notReady.add(STEVE);
        enabledSteve();
        assertEquals(0, svc.senderAttempts);
        assertEquals(0, svc.listenerRegistrations);
        assertFalse(svc.connections.get(STEVE).connected);
        assertEquals(List.of(), events);
    }

    @Test
    void sessionEndsWhenPlayerIsNoLongerReady() {
        FakeVoicechat.Connection c = enabledSteve();
        FakeVoicechat.Sender sender = svc.senders.get(STEVE);
        notReady.add(STEVE);
        sessions.tick();
        assertTrue(svc.senders.isEmpty());
        assertTrue(svc.listeners.isEmpty());
        assertFalse(c.connected);
        assertEquals(List.of(), text, "no pose for a player who is no longer ready");
        sessions.onMic(mic(false, false, OPUS));
        assertEquals(List.of("reset"), sender.calls);
    }

    @Test
    void failedEnableRollsBackSender() {
        svc.refuseListeners = true;
        FakeVoicechat.Connection c = enabledSteve();
        assertEquals(1, svc.senderRegistrations);
        assertTrue(svc.senders.isEmpty(), "a sender left in SVC's map would block this player until restart");
        assertTrue(svc.listeners.isEmpty());
        assertFalse(c.connected);
        assertEquals(List.of(), events);
        assertEquals(1, warnings.size());

        svc.refuseListeners = false;
        sessions.enable(STEVE);
        assertTrue(svc.senders.containsKey(STEVE));
        assertEquals(List.of("enabled " + STEVE), events);
    }

    @Test
    void senderIsUnregisteredEvenWhenTheListenerUnregisterFails() {
        FakeVoicechat.Connection c = enabledSteve();
        svc.failListenerUnregister = true;
        assertThrows(IllegalStateException.class, () -> sessions.disable(STEVE));
        assertFalse(svc.senders.containsKey(STEVE), "a sender left in SVC's map would block this player until restart");
        assertFalse(c.connected, "the speaker icon goes off too");
        assertEquals(List.of("enabled " + STEVE, "disabled " + STEVE), events);
    }

    @Test
    void failedEnableUnregistersTheSenderEvenWhenTheListenerUnregisterFails() {
        FakeVoicechat.Connection c = svc.join(STEVE);
        c.failConnect = true;
        svc.failListenerUnregister = true;
        positions.update(Map.of(STEVE, new Pose(1, 2, 3, 4, 5, "world")));
        assertThrows(IllegalStateException.class, () -> sessions.enable(STEVE));
        assertFalse(svc.senders.containsKey(STEVE));
        assertEquals(List.of(), events);
    }

    @Test
    void noHeardFramesAfterDisable() {
        enabledSteve();
        // SVC's network thread may already hold the listener when the main thread unregisters it.
        FakeVoicechat.Listener listener = svc.listeners.get(STEVE);
        sessions.disable(STEVE);
        listener.callback().accept(staticPacket(OPUS));
        assertEquals(List.of(), binary);
    }

    @Test
    void disableClearsDeafen() {
        FakeVoicechat.Connection c = enabledSteve();
        sessions.onDeafen(STEVE, true);
        assertTrue(c.disabled);
        sessions.disable(STEVE);
        assertFalse(c.disabled);
    }

    @Test
    void micAfterDisableIsDropped() {
        FakeVoicechat.Connection c = enabledSteve();
        FakeVoicechat.Sender sender = svc.senders.get(STEVE);
        sessions.disable(STEVE);
        assertFalse(svc.senders.containsKey(STEVE));
        assertFalse(svc.listeners.containsKey(STEVE));
        assertFalse(c.connected);
        assertEquals(List.of("enabled " + STEVE, "disabled " + STEVE), events);
        // The stale sender still says it can send, so only the session lookup keeps it quiet.
        assertDoesNotThrow(() -> sessions.onMic(mic(false, false, OPUS)));
        assertDoesNotThrow(() -> sessions.onMic(mic(false, true, new byte[0])));
        assertEquals(List.of("reset"), sender.calls, "only the end of the stream, sent while the sender was still registered");
    }

    @Test
    void hiddenSpeakerIsNeitherHeardNorNamed() {
        hidden.put(STEVE, Set.of(ALEX));
        enabledSteve();
        SoundPacket voice = FakeVoicechat.packet(EntitySoundPacket.class, CHANNEL, ALEX, 1, OPUS,
                Map.of("getEntityUuid", ALEX, "isWhispering", false, "getDistance", 16f));
        svc.hear(STEVE, voice);
        assertEquals(List.of(), binary, "from the very first frame, before any tick");

        // A group's audio has no position and the mod plays it too, but nothing in it says who speaks. SVC's channel is the speaker's id.
        SoundPacket group = FakeVoicechat.packet(StaticSoundPacket.class, ALEX, ALEX, 7, OPUS, Map.of());
        svc.hear(STEVE, group);
        HeardFrame heard = onlyHeard();
        assertEquals(new UUID(0, 0), heard.sender(), "the page may know this player's name from before");
        assertNotEquals(ALEX, heard.channelId());
        svc.hear(STEVE, group);
        assertEquals(heard.channelId(), HeardFrame.decodeFromBackend(ByteBuffer.wrap(binary.get(1))).channelId(), "still one stream");
        sessions.tick();
        assertEquals(List.of(), names());

        hidden.clear();
        sessions.tick();
        svc.hear(STEVE, voice);
        assertEquals(3, binary.size());
        sessions.tick();
        assertEquals(List.of(namesMsg(STEVE, Map.of(ALEX, "Alex"))), names());
    }

    @Test
    void nothingIsAnnouncedWhileThePlayerIsHidden() {
        hidden.put(ALEX, Set.of(STEVE));
        FakeVoicechat.Connection c = enabledSteve();
        assertTrue(svc.senders.containsKey(STEVE), "voice itself works");
        sessions.onDeafen(STEVE, true);
        assertFalse(c.connected);
        assertFalse(c.disabled);
        svc.hear(STEVE, staticPacket(OPUS));
        assertEquals(List.of(), binary, "deafen still works");

        hidden.clear();
        sessions.tick();
        assertTrue(c.connected);
        assertTrue(c.disabled);

        hidden.put(ALEX, Set.of(STEVE));
        sessions.disable(STEVE);
        sessions.tick();
        assertTrue(c.connected, "SVC would announce the change to everyone");

        hidden.clear();
        sessions.tick();
        assertFalse(c.connected);
        assertFalse(c.disabled);
    }

    @Test
    void micWhenCannotSendIsDropped() {
        enabledSteve();
        FakeVoicechat.Sender sender = svc.senders.get(STEVE);
        sender.canSend = false;
        sessions.onMic(mic(true, false, OPUS));
        assertEquals(List.of(), sender.calls);
    }

    @Test
    void endOfSpeechCallsReset() {
        enabledSteve();
        FakeVoicechat.Sender sender = svc.senders.get(STEVE);
        sessions.onMic(mic(true, false, OPUS));
        sessions.onMic(mic(false, true, new byte[0]));
        assertEquals(List.of("whispering true", "send 3", "reset"), sender.calls);
    }

    @Test
    void listenerDropsWithoutListenPermission() {
        noListen.add(STEVE);
        FakeVoicechat.Connection c = enabledSteve();
        svc.hear(STEVE, staticPacket(OPUS));
        assertEquals(List.of(), binary);

        noListen.clear();
        sessions.tick();
        svc.hear(STEVE, staticPacket(OPUS));
        assertEquals(1, binary.size());

        sessions.onDeafen(STEVE, true);
        assertTrue(c.disabled);
        sessions.tick();
        svc.hear(STEVE, staticPacket(OPUS));
        assertEquals(1, binary.size());
    }

    @Test
    void entityPacketUsesCachedPosition() {
        enabledSteve();
        positions.update(Map.of(STEVE, new Pose(1, 2, 3, 0, 0, "world"), ALEX, new Pose(10.5, 64.62, -3.25, 90, 0, "world")));
        svc.hear(STEVE, FakeVoicechat.packet(EntitySoundPacket.class, CHANNEL, ALEX, 42, OPUS,
                Map.of("getEntityUuid", ALEX, "isWhispering", true, "getDistance", 16f)));
        assertEquals(new HeardFrame(STEVE, CHANNEL, ALEX, (byte) 0, true, 16f, 10.5, 64.62, -3.25, 42, OPUS), onlyHeard());
    }

    @Test
    void unknownEntityBecomesStatic() {
        enabledSteve();
        svc.hear(STEVE, FakeVoicechat.packet(EntitySoundPacket.class, CHANNEL, ALEX, 42, OPUS,
                Map.of("getEntityUuid", ALEX, "isWhispering", false, "getDistance", 16f)));
        assertEquals(new HeardFrame(STEVE, CHANNEL, ALEX, (byte) 2, false, 16f, 0, 0, 0, 42, OPUS), onlyHeard());
    }

    @Test
    void locationalStaticAndOtherPackets() {
        enabledSteve();
        svc.hear(STEVE, FakeVoicechat.packet(LocationalSoundPacket.class, CHANNEL, ALEX, 1, OPUS,
                Map.of("getPosition", FakeVoicechat.position(5, 6, 7), "getDistance", 24f)));
        svc.hear(STEVE, staticPacket(OPUS));
        svc.hear(STEVE, FakeVoicechat.packet(SoundPacket.class, CHANNEL, ALEX, 9, new byte[0], Map.of()));
        assertEquals(List.of(
                new HeardFrame(STEVE, CHANNEL, ALEX, (byte) 1, false, 24f, 5, 6, 7, 1, OPUS),
                new HeardFrame(STEVE, CHANNEL, ALEX, (byte) 2, false, 0f, 0, 0, 0, 7, OPUS),
                new HeardFrame(STEVE, CHANNEL, ALEX, (byte) 2, false, 0f, 0, 0, 0, 9, new byte[0])),
                binary.stream().map(b -> HeardFrame.decodeFromBackend(ByteBuffer.wrap(b))).toList());
    }

    @Test
    void oversizedOpusIsDropped() {
        enabledSteve();
        assertDoesNotThrow(() -> svc.hear(STEVE, staticPacket(new byte[Protocol.MAX_OPUS + 1])));
        assertEquals(List.of(), binary);
    }

    @Test
    void tickSendsPosesAndDisablesPlayersWhoLeftOrConnectedTheMod() {
        enabledSteve();
        FakeVoicechat.Connection alex = svc.join(ALEX);
        sessions.enable(ALEX);
        positions.update(Map.of(STEVE, new Pose(1.5, 2, 3, 90, -10, "world"), ALEX, new Pose(0, 0, 0, 0, 0, "world")));
        sessions.tick();
        JsonObject pose = new JsonObject();
        pose.addProperty("t", "pose");
        pose.addProperty("uuid", STEVE.toString());
        pose.addProperty("x", 1.5);
        pose.addProperty("y", 2.0);
        pose.addProperty("z", 3.0);
        pose.addProperty("yaw", 90f);
        pose.addProperty("pitch", -10f);
        assertTrue(text.contains(pose));
        assertEquals(2, text.size());

        text.clear();
        alex.installed = true;
        notReady.add(ALEX);
        svc.connections.remove(STEVE);
        positions.update(Map.of(ALEX, new Pose(0, 0, 0, 0, 0, "world")));
        sessions.tick();
        assertEquals(List.of(), text);
        assertTrue(svc.senders.isEmpty());
        assertTrue(svc.listeners.isEmpty());
        assertEquals(Set.of("disabled " + STEVE, "disabled " + ALEX), new HashSet<>(events.subList(2, events.size())));
    }

    @Test
    void deafenAndModConnectedOnlyTouchEnabledPlayers() {
        FakeVoicechat.Connection alex = svc.join(ALEX);
        sessions.onDeafen(ALEX, true);
        assertFalse(alex.disabled);

        FakeVoicechat.Connection steve = enabledSteve();
        sessions.onDeafen(STEVE, true);
        assertTrue(steve.disabled);
        svc.hear(STEVE, staticPacket(OPUS));
        assertEquals(List.of(), binary, "deafen stops heard audio at once, not on the next tick");

        sessions.onModConnected(ALEX);
        sessions.onModConnected(STEVE);
        assertFalse(svc.senders.containsKey(STEVE));
        assertEquals(List.of("enabled " + STEVE, "disabled " + STEVE), events);
    }

    @Test
    void namesSentOnceForNewPlayerSender() {
        enabledSteve();
        svc.hear(STEVE, staticPacket(OPUS));
        svc.hear(STEVE, staticPacket(OPUS));
        sessions.tick();
        assertEquals(List.of(namesMsg(STEVE, Map.of(ALEX, "Alex"))), names());

        svc.hear(STEVE, staticPacket(OPUS));
        sessions.tick();
        assertEquals(1, names().size(), "a sender is named once per session");
    }

    @Test
    void nonPlayerSendersNotNamed() {
        enabledSteve();
        UUID plugin = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
        svc.hear(STEVE, staticFrom(plugin, OPUS));
        sessions.tick();
        assertEquals(List.of(), names());

        svc.hear(STEVE, staticFrom(plugin, OPUS));
        svc.hear(STEVE, staticPacket(OPUS));
        sessions.tick();
        assertEquals(List.of(namesMsg(STEVE, Map.of(ALEX, "Alex"))), names());
    }

    @Test
    void namesForgottenOnDisable() {
        enabledSteve();
        svc.hear(STEVE, staticPacket(OPUS));
        sessions.tick();
        sessions.disable(STEVE);
        sessions.enable(STEVE);
        svc.hear(STEVE, staticPacket(OPUS));
        sessions.tick();
        assertEquals(2, names().size());
        assertEquals(namesMsg(STEVE, Map.of(ALEX, "Alex")), names().getLast());
    }

    @Test
    void enableOnRunningSessionForgetsNames() {
        enabledSteve();
        svc.hear(STEVE, staticPacket(OPUS));
        sessions.tick();
        // A new tab or a relay reconnect: the relay sends enable again and the new page has no names yet.
        sessions.enable(STEVE);
        svc.hear(STEVE, staticPacket(OPUS));
        sessions.tick();
        assertEquals(List.of(namesMsg(STEVE, Map.of(ALEX, "Alex")), namesMsg(STEVE, Map.of(ALEX, "Alex"))), names());
        assertEquals(1, svc.senderAttempts);
        assertEquals(List.of("enabled " + STEVE, "enabled " + STEVE), events);
    }

    @Test
    void atMostFiftyNamesPerMessage() {
        enabledSteve();
        for (int i = 0; i < 60; i++) {
            UUID speaker = new UUID(0, 0x100 + i);
            online.put(speaker, "Player" + i);
            svc.hear(STEVE, staticFrom(speaker, OPUS));
        }
        sessions.tick();
        sessions.tick();
        assertEquals(2, names().size());
        assertEquals(50, names().get(0).getAsJsonObject("names").size());
        assertEquals(10, names().get(1).getAsJsonObject("names").size());
    }
}
