package io.github.voicegate.paper;

import de.maxhenkel.voicechat.api.Position;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiolistener.PlayerAudioListener;
import de.maxhenkel.voicechat.api.audiosender.AudioSender;
import de.maxhenkel.voicechat.api.packets.EntitySoundPacket;
import de.maxhenkel.voicechat.api.packets.LocationalSoundPacket;
import de.maxhenkel.voicechat.api.packets.SoundPacket;
import io.github.voicegate.core.HeardFrame;
import io.github.voicegate.core.MicFrame;
import io.github.voicegate.paper.PositionCache.Pose;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * One web player bridged into Simple Voice Chat: what they hear goes to the relay, their mic goes to SVC.
 * {@link #heard} runs on SVC's network thread and {@link #mic} on the relay client's thread, so neither touches Bukkit; the main thread keeps {@link #mayListen}, {@link #hidden} and {@link #deafened} up to date for them.
 */
final class VoiceSession {
    private static final byte ENTITY = 0;
    private static final byte LOCATIONAL = 1;
    private static final byte STATIC = 2;
    private static final UUID NOBODY = new UUID(0, 0);

    final UUID player;
    /** The API instance the sender and listener were registered with, so they are unregistered with the same one. */
    final VoicechatServerApi api;
    final AudioSender sender;
    PlayerAudioListener listener;
    volatile boolean mayListen;
    /** Players this one cannot see (vanished, or spectating). Never changed in place, only replaced. */
    volatile Set<UUID> hidden = Set.of();
    /** The page's deafen button. Kept here and not read back from SVC, which is not always told; see {@link VoiceSessions}. */
    volatile boolean deafened;
    /** Set first on disable, since SVC's network thread may still hold the listener for a moment. */
    volatile boolean closed;
    /** Senders heard since the last tick; the main thread names the players among them. */
    final Set<UUID> newSenders = ConcurrentHashMap.newKeySet();
    /** Main thread only. Oldest first, so the oldest is dropped past {@link VoiceSessions#MAX_NAMED}. */
    final Set<UUID> named = new LinkedHashSet<>();
    /** Stand-ins for the channels of hidden speakers, kept so that each stays one stream for the page. */
    private final Map<UUID, UUID> hiddenChannels = new ConcurrentHashMap<>();
    private final PositionCache positions;
    private final Consumer<byte[]> out;

    VoiceSession(UUID player, VoicechatServerApi api, AudioSender sender, PositionCache positions, Consumer<byte[]> out) {
        this.player = player;
        this.api = api;
        this.sender = sender;
        this.positions = positions;
        this.out = out;
    }

    // SVC calls audio listeners before its own disabled and permission checks, so they are repeated here.
    void heard(SoundPacket packet) {
        if (closed || !mayListen || deafened) return;
        // SVC sends by distance only and leaves it to the mod to stay silent for a speaker the player cannot see.
        if (packet instanceof EntitySoundPacket entity && hidden.contains(entity.getEntityUuid())) return;
        // A group's audio reaches its members either way, but without saying who it is. SVC uses the speaker's id for the channel too.
        UUID sender = packet.getSender();
        UUID channel = packet.getChannelId();
        if (hidden.contains(sender)) {
            sender = NOBODY;
            channel = hiddenChannels.computeIfAbsent(channel, id -> UUID.randomUUID());
        }
        newSenders.add(sender);
        byte kind = STATIC;
        boolean whisper = false;
        float distance = 0;
        double x = 0, y = 0, z = 0;
        if (packet instanceof EntitySoundPacket entity) {
            whisper = entity.isWhispering();
            distance = entity.getDistance();
            Pose pose = positions.get(entity.getEntityUuid()).orElse(null);
            if (pose != null) {
                kind = ENTITY;
                x = pose.x();
                y = pose.y();
                z = pose.z();
            }
        } else if (packet instanceof LocationalSoundPacket locational) {
            kind = LOCATIONAL;
            distance = locational.getDistance();
            Position p = locational.getPosition();
            x = p.getX();
            y = p.getY();
            z = p.getZ();
        }
        try {
            out.accept(new HeardFrame(player, channel, sender, kind, whisper, distance, x, y, z,
                    packet.getSequenceNumber(), packet.getOpusEncodedData()).encodeForRelay());
        } catch (IllegalArgumentException tooLong) {
            // Opus larger than the protocol allows; the browser could not decode it anyway.
        }
    }

    void mic(MicFrame frame) {
        try {
            // False once SVC dropped the sender (the mod connected, or it was unregistered).
            if (!sender.canSend()) return;
            if (frame.end()) {
                sender.reset();
            } else {
                sender.whispering(frame.whisper());
                sender.send(frame.opus());
            }
        } catch (RuntimeException e) {
            // A frame racing an unregister must not break the relay connection's thread.
        }
    }
}
