package io.github.voicegate.paper;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.events.CreateGroupEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.JoinGroupEvent;
import de.maxhenkel.voicechat.api.events.LeaveGroupEvent;
import de.maxhenkel.voicechat.api.events.PlayerConnectedEvent;
import de.maxhenkel.voicechat.api.events.PlayerStateChangedEvent;
import de.maxhenkel.voicechat.api.events.RemoveGroupEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import io.github.voicegate.core.Clock;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bstats.bukkit.Metrics;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/** Connects this server to the voice relay so players can use Simple Voice Chat from a browser. */
public final class VoiceGatePlugin extends JavaPlugin implements Listener {
    private static final int BSTATS_ID = 36402;

    private Settings settings;
    private Metrics metrics;
    private RelayRouter router;
    private Ticker ticker;
    private RelayClient relay;
    private Presence presence;
    private PositionCache positions;
    /** Null while VoiceGate is not configured. Volatile because placeholders are read from any thread. */
    private volatile VoiceSessions sessions;
    private GroupBridge groups;
    private volatile VoicechatServerApi voicechat;
    private final AtomicBoolean groupsChangeScheduled = new AtomicBoolean();
    private final Queue<UUID> removedGroups = new ConcurrentLinkedQueue<>();

    @Override public void onEnable() {
        saveDefaultConfig();
        settings = Settings.load(getConfig());
        router = new RelayRouter(this::onMainThread);
        ticker = new Ticker(getLogger());
        BukkitVoicechatService service = getServer().getServicesManager().load(BukkitVoicechatService.class);
        if (service != null) service.registerPlugin(new Voicechat());
        else getLogger().severe("Simple Voice Chat did not provide its API, so web voice stays off until it does and the server restarts");
        getServer().getScheduler().runTaskTimer(this, ticker, Ticker.PERIOD, Ticker.PERIOD);
        // Registered even when not configured, so players hear that voice is unavailable instead of an unknown command.
        VoiceCommand command = new VoiceCommand(this, this::onMainThread);
        router.on("linkResult", command::onLinkResult);
        router.on("unlinked", command::onUnlinked);
        try {
            metrics = new Metrics(this, BSTATS_ID);
        } catch (RuntimeException | LinkageError e) {
            // Paper disables a plugin whose onEnable throws, which would turn web voice off.
            getLogger().warning("Could not start bStats: " + e);
        }
        // Also when not configured, so the placeholder reads false instead of showing up as typed.
        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            new Placeholders(getPluginMeta().getVersion(), this::inWebVoice).register();
        }
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS,
                event -> event.registrar().register(settings.command(), "Join voice chat from a browser", settings.aliases(), command));

        String problem = settings.problem();
        if (problem != null) {
            getLogger().severe(problem + ". VoiceGate will not connect until this is fixed and the server restarts.");
            return;
        }
        // Without a relay connection the command says that voice is unavailable, instead of linking a page that stays silent.
        if (service == null) return;
        relay = new RelayClient(getLogger(), settings.relayUrl(), settings.serverName(), settings.secret(), router::text, router::binary, router::welcome);
        presence = new Presence(new ServerState(), relay::sendText);
        positions = new PositionCache();
        Seen seen = new Seen();
        sessions = new VoiceSessions(this::voicechat, positions, presence::ready, this::canListen, seen, this::playerName,
                relay::sendText, relay::sendBinary, getLogger()::warning);
        sessions.listen(router);
        // The member counts leave out hidden players, or a vanished one would show as one member too many.
        groups = new GroupBridge(this::voicechat,
                () -> getServer().getOnlinePlayers().stream().map(Player::getUniqueId).filter(uuid -> !seen.hiddenFromAnyone(uuid)).toList(),
                uuid -> hasPermission(uuid, GroupBridge.GROUPS_PERMISSION), sessions::deafened, Clock.SYSTEM, relay::sendText);
        groups.listen(router);
        sessions.onEnabled(groups::enabled);
        sessions.onDisabled(groups::disabled);
        ticker.add(presence::tick);
        ticker.add(this::snapshotPositions);
        ticker.add(sessions::tick);
        ticker.add(groups::tick);
        router.onWelcome(presence::sendRoster);
        getServer().getPluginManager().registerEvents(this, this);
        relay.start();
    }

    @Override public void onDisable() {
        if (metrics != null) metrics.shutdown();
        if (sessions != null) sessions.disableAll();
        if (groups != null) groups.close();
        if (relay != null) relay.close();
    }

    @EventHandler(priority = EventPriority.MONITOR) public void onQuit(PlayerQuitEvent event) {
        UUID player = event.getPlayer().getUniqueId();
        sessions.disable(player);
        groups.quit(player);
        presence.quit(player);
    }

    Settings settings() {
        return settings;
    }

    RelayRouter router() {
        return router;
    }

    Ticker ticker() {
        return ticker;
    }

    /** Null while VoiceGate is not configured. */
    RelayClient relay() {
        return relay;
    }

    /** Null while VoiceGate is not configured. */
    Presence presence() {
        return presence;
    }

    /** Null until Simple Voice Chat has started its server. */
    VoicechatServerApi voicechat() {
        return voicechat;
    }

    private boolean inWebVoice(UUID uuid) {
        VoiceSessions sessions = this.sessions;
        return sessions != null && sessions.active(uuid);
    }

    private boolean canListen(UUID uuid) {
        return hasPermission(uuid, VoiceSessions.LISTEN_PERMISSION);
    }

    private String playerName(UUID uuid) {
        Player player = getServer().getPlayer(uuid);
        return player == null ? null : player.getName();
    }

    private boolean hasPermission(UUID uuid, Permission permission) {
        Player player = getServer().getPlayer(uuid);
        return player != null && player.hasPermission(permission);
    }

    private void snapshotPositions() {
        Map<UUID, PositionCache.Pose> poses = new HashMap<>();
        for (Player player : getServer().getOnlinePlayers()) {
            Location eye = player.getEyeLocation();
            poses.put(player.getUniqueId(), new PositionCache.Pose(eye.getX(), eye.getY(), eye.getZ(), eye.getYaw(), eye.getPitch(), eye.getWorld().getName()));
        }
        positions.update(poses);
    }

    private void onMainThread(Runnable task) {
        try {
            if (isEnabled()) getServer().getScheduler().runTask(this, task);
        } catch (IllegalPluginAccessException ignored) {
            // Disabled in the meantime; nothing left to update.
        }
    }

    private final class Voicechat implements VoicechatPlugin {
        @Override public String getPluginId() {
            return "voicegate";
        }

        @Override public void initialize(VoicechatApi api) {
            if (api instanceof VoicechatServerApi server) voicechat = server;
        }

        @Override public void registerEvents(EventRegistration registration) {
            registration.registerEvent(VoicechatServerStartedEvent.class, event -> voicechat = event.getVoicechat());
            // Delivered on SVC's network thread.
            registration.registerEvent(PlayerConnectedEvent.class, event -> {
                VoicechatConnection connection = event.getConnection();
                if (connection == null) return;
                UUID player = connection.getPlayer().getUuid();
                onMainThread(() -> {
                    if (sessions != null) sessions.onModConnected(player);
                });
            });
            // These may come from any thread, and the group ones before the change happens; GroupBridge reads the result on its next tick.
            registration.registerEvent(JoinGroupEvent.class, event -> groupsChanged());
            registration.registerEvent(LeaveGroupEvent.class, event -> groupsChanged());
            registration.registerEvent(CreateGroupEvent.class, event -> groupsChanged());
            registration.registerEvent(PlayerStateChangedEvent.class, event -> groupsChanged());
            registration.registerEvent(RemoveGroupEvent.class, event -> {
                removedGroups.add(event.getGroup().getId());
                groupsChanged();
            });
        }

        /** A burst of events schedules one main-thread task. */
        private void groupsChanged() {
            if (!groupsChangeScheduled.compareAndSet(false, true)) return;
            onMainThread(() -> {
                // Cleared first, so an event arriving while this runs schedules the next task.
                groupsChangeScheduled.set(false);
                for (UUID removed; (removed = removedGroups.poll()) != null; ) {
                    if (groups != null) groups.onGroupRemoved(removed);
                }
                if (groups != null) groups.onGroupsChanged();
            });
        }
    }

    private final class Seen implements VoiceSessions.Visibility {
        @Override public Set<UUID> hiddenFrom(UUID uuid) {
            Player viewer = getServer().getPlayer(uuid);
            if (viewer == null) return Set.of();
            Set<UUID> hidden = new HashSet<>();
            for (Player other : getServer().getOnlinePlayers()) {
                // The game sends spectators only to other spectators.
                if (!viewer.canSee(other) || other.getGameMode() == GameMode.SPECTATOR && viewer.getGameMode() != GameMode.SPECTATOR) {
                    hidden.add(other.getUniqueId());
                }
            }
            return hidden;
        }

        @Override public boolean hiddenFromAnyone(UUID uuid) {
            Player player = getServer().getPlayer(uuid);
            if (player == null) return false;
            for (Player other : getServer().getOnlinePlayers()) if (!other.canSee(player)) return true;
            return false;
        }
    }

    private final class ServerState implements Presence.StateSource {
        @Override public Map<UUID, String> online() {
            Map<UUID, String> online = new LinkedHashMap<>();
            for (Player player : getServer().getOnlinePlayers()) online.put(player.getUniqueId(), player.getName());
            return online;
        }

        @Override public boolean modInstalled(UUID uuid) {
            VoicechatServerApi api = voicechat;
            VoicechatConnection connection = api == null ? null : api.getConnectionOf(uuid);
            return connection != null && connection.isInstalled();
        }
    }
}
