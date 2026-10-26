package io.github.voicegate.paper;

import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.Position;
import de.maxhenkel.voicechat.api.ServerPlayer;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiolistener.PlayerAudioListener;
import de.maxhenkel.voicechat.api.audiosender.AudioSender;
import de.maxhenkel.voicechat.api.config.ConfigAccessor;
import de.maxhenkel.voicechat.api.packets.SoundPacket;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/** Just enough of Simple Voice Chat's server API for the voice session tests. */
final class FakeVoicechat {
    final Map<UUID, Connection> connections = new HashMap<>();
    final Map<UUID, Sender> senders = new HashMap<>();
    final Map<UUID, Listener> listeners = new HashMap<>();
    int senderAttempts;
    int senderRegistrations;
    int listenerRegistrations;
    boolean refuseSenders;
    boolean refuseListeners;
    boolean failListenerUnregister;
    final Map<UUID, Group> groups = new LinkedHashMap<>();
    boolean groupsEnabled = true;
    /** Another plugin cancelling every group change. */
    boolean cancelGroupChanges;
    final VoicechatServerApi api = proxy(VoicechatServerApi.class, Map.of(), (name, args) -> switch (name) {
        case "getConnectionOf" -> connections.get((UUID) args[0]);
        case "createAudioSender" -> new Sender(((VoicechatConnection) args[0]).getPlayer().getUuid());
        case "registerAudioSender" -> {
            senderAttempts++;
            Sender s = (Sender) args[0];
            if (refuseSenders || senders.containsKey(s.player)) yield false;
            senderRegistrations++;
            senders.put(s.player, s);
            yield true;
        }
        case "unregisterAudioSender" -> senders.remove(((Sender) args[0]).player) != null;
        case "playerAudioListenerBuilder" -> new Builder();
        case "registerAudioListener" -> {
            if (refuseListeners) yield false;
            listenerRegistrations++;
            Listener l = (Listener) args[0];
            listeners.put(l.player, l);
            yield true;
        }
        case "unregisterAudioListener" -> {
            if (failListenerUnregister) throw new IllegalStateException("listener unregister failed");
            yield listeners.remove(((Listener) args[0]).player) != null;
        }
        case "getGroups" -> List.copyOf(groups.values());
        case "groupBuilder" -> new FakeGroup.Builder();
        case "getServerConfig" -> proxy(ConfigAccessor.class, Map.of(), (method, a) -> {
            if (method.equals("getBoolean") && a[0].equals("enable_groups")) return groupsEnabled;
            throw new UnsupportedOperationException(method + " " + a[0]);
        });
        default -> throw new UnsupportedOperationException(name);
    });

    Connection join(UUID player) {
        Connection c = new Connection(player, this);
        connections.put(player, c);
        return c;
    }

    interface Handler {
        Object call(String method, Object[] args);
    }

    /** An interface whose methods answer from {@code values} by name, or from {@code handler}. */
    static <T> T proxy(Class<T> type, Map<String, Object> values, Handler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            if (values.containsKey(method.getName())) return values.get(method.getName());
            return handler.call(method.getName(), args);
        }));
    }

    static <T extends SoundPacket> T packet(Class<T> type, UUID channel, UUID sender, long seq, byte[] opus, Map<String, Object> more) {
        Map<String, Object> values = new HashMap<>(more);
        values.put("getChannelId", channel);
        values.put("getSender", sender);
        values.put("getSequenceNumber", seq);
        values.put("getOpusEncodedData", opus);
        return proxy(type, values, (name, args) -> {
            throw new UnsupportedOperationException(name);
        });
    }

    static Position position(double x, double y, double z) {
        return proxy(Position.class, Map.of("getX", x, "getY", y, "getZ", z), (name, args) -> {
            throw new UnsupportedOperationException(name);
        });
    }

    /** A group made by another plugin; persistent, so SVC's cleanup of empty groups keeps it. */
    FakeGroup addGroup(String name, String password, boolean hidden, Group.Type type) {
        FakeGroup g = new FakeGroup(UUID.nameUUIDFromBytes(name.getBytes()), name, password, true, hidden, type);
        groups.put(g.id(), g);
        return g;
    }

    static final class Connection implements VoicechatConnection {
        final UUID player;
        private final FakeVoicechat svc;
        boolean installed;
        boolean connected;
        boolean disabled;
        boolean failConnect;
        Group group;

        Connection(UUID player, FakeVoicechat svc) {
            this.player = player;
            this.svc = svc;
        }

        @Override public Group getGroup() {
            return group;
        }

        @Override public boolean isInGroup() {
            return group != null;
        }

        // Like SVC: a group that is not on the server yet is added first, no password is checked, and only leaving removes empty non-persistent groups.
        @Override public void setGroup(Group group) {
            if (svc.cancelGroupChanges) return;
            if (group == null) {
                this.group = null;
                svc.groups.values().removeIf(g -> !g.isPersistent()
                        && svc.connections.values().stream().noneMatch(c -> c.group != null && c.group.getId().equals(g.getId())));
                return;
            }
            svc.groups.putIfAbsent(group.getId(), group);
            this.group = svc.groups.get(group.getId());
        }

        @Override public boolean isConnected() {
            return connected;
        }

        @Override public void setConnected(boolean connected) {
            if (connected && failConnect) throw new IllegalStateException("setConnected failed");
            this.connected = connected;
        }

        @Override public boolean isDisabled() {
            return disabled;
        }

        @Override public void setDisabled(boolean disabled) {
            this.disabled = disabled;
        }

        @Override public boolean isInstalled() {
            return installed;
        }

        @Override public ServerPlayer getPlayer() {
            return proxy(ServerPlayer.class, Map.of("getUuid", player), (name, args) -> {
                throw new UnsupportedOperationException(name);
            });
        }
    }

    static final class Sender implements AudioSender {
        final UUID player;
        final List<String> calls = new ArrayList<>();
        boolean canSend = true;
        private boolean whispering;

        Sender(UUID player) {
            this.player = player;
        }

        @Override public AudioSender whispering(boolean whispering) {
            this.whispering = whispering;
            calls.add("whispering " + whispering);
            return this;
        }

        @Override public boolean isWhispering() {
            return whispering;
        }

        @Override public AudioSender sequenceNumber(long sequenceNumber) {
            throw new UnsupportedOperationException();
        }

        @Override public boolean canSend() {
            return canSend;
        }

        @Override public boolean send(byte[] opus) {
            calls.add("send " + opus.length);
            return true;
        }

        @Override public boolean reset() {
            calls.add("reset");
            return true;
        }
    }

    record Listener(UUID player, UUID id, Consumer<SoundPacket> callback) implements PlayerAudioListener {
        @Override public UUID getPlayerUuid() {
            return player;
        }

        @Override public UUID getListenerId() {
            return id;
        }
    }

    static final class Builder implements PlayerAudioListener.Builder {
        private UUID player;
        private Consumer<SoundPacket> callback;

        @Override public PlayerAudioListener.Builder setPlayer(ServerPlayer player) {
            return setPlayer(player.getUuid());
        }

        @Override public PlayerAudioListener.Builder setPlayer(UUID player) {
            this.player = player;
            return this;
        }

        @Override public PlayerAudioListener.Builder setPacketListener(Consumer<SoundPacket> callback) {
            this.callback = callback;
            return this;
        }

        @Override public PlayerAudioListener build() {
            return new Listener(player, UUID.randomUUID(), callback);
        }
    }

    /** Hands a packet to the player's registered listener, as SVC's network thread would. */
    void hear(UUID player, SoundPacket packet) {
        Listener l = listeners.get(player);
        if (l != null) l.callback().accept(packet);
    }
}
