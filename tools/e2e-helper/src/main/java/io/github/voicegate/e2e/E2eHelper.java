package io.github.voicegate.e2e;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiochannel.EntityAudioChannel;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import de.maxhenkel.voicechat.api.opus.OpusEncoder;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

/** Console commands for the bench. Every answer is a log line starting with "VGH ", which the bench reads from the server log. */
public final class E2eHelper extends JavaPlugin implements VoicechatPlugin {
    private static final int SAMPLES = 960;
    private static final long FRAME_NANOS = 20_000_000;

    private volatile VoicechatServerApi api;
    // Counts instead of a line per packet, so a load run is not measuring the helper's own logging.
    private final Map<String, AtomicInteger> mic = new ConcurrentHashMap<>();

    @Override public void onEnable() {
        BukkitVoicechatService service = getServer().getServicesManager().load(BukkitVoicechatService.class);
        if (service == null) throw new IllegalStateException("Simple Voice Chat is not installed");
        service.registerPlugin(this);
    }

    @Override public String getPluginId() {
        return "voicegate-e2e";
    }

    @Override public void initialize(VoicechatApi api) {
        if (api instanceof VoicechatServerApi server) this.api = server;
    }

    @Override public void registerEvents(EventRegistration registration) {
        registration.registerEvent(VoicechatServerStartedEvent.class, event -> api = event.getVoicechat());
        registration.registerEvent(MicrophonePacketEvent.class, event -> {
            VoicechatConnection sender = event.getSenderConnection();
            String key = sender == null ? "none" : sender.getPlayer().getUuid().toString();
            mic.computeIfAbsent(key, k -> new AtomicInteger()).incrementAndGet();
        });
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            run(args);
        } catch (RuntimeException | IOException e) {
            getLogger().warning("VGH error " + e);
        }
        return true;
    }

    private void run(String[] args) throws IOException {
        String op = args.length > 0 ? args[0] : "";
        switch (op) {
            case "play" -> play(player(args[1]), Integer.parseInt(args[2]));
            case "fixtures" -> fixtures(Path.of(args[1]), Integer.parseInt(args[2]));
            case "mic" -> {
                if (args.length > 1 && args[1].equals("reset")) mic.clear();
                StringBuilder line = new StringBuilder("VGH mic");
                mic.forEach((uuid, count) -> line.append(' ').append(uuid).append('=').append(count.get()));
                getLogger().info(line.toString());
            }
            case "hide" -> {
                Player player = player(args[1]);
                // What a vanish plugin does.
                for (Player other : getServer().getOnlinePlayers()) {
                    if (other == player) continue;
                    if (args[2].equals("on")) other.hidePlayer(this, player);
                    else other.showPlayer(this, player);
                }
                getLogger().info("VGH hide " + player.getName() + " " + args[2]);
            }
            case "grant" -> {
                Player player = player(args[1]);
                // What a permissions plugin grant looks like to other plugins.
                player.addAttachment(this, args[2], true);
                getLogger().info("VGH grant " + player.getName() + " " + args[2]);
            }
            case "conn" -> {
                Player player = player(args[1]);
                VoicechatConnection c = api == null ? null : api.getConnectionOf(player.getUniqueId());
                getLogger().info("VGH conn " + player.getName() + (c == null ? " none"
                        : " installed=" + c.isInstalled() + " connected=" + c.isConnected() + " disabled=" + c.isDisabled())
                        + " listen=" + player.hasPermission("voicechat.listen") + " speak=" + player.hasPermission("voicechat.speak"));
            }
            default -> getLogger().info("VGH usage: play <player> <frames> | fixtures <dir> <count> | mic [reset] | hide <player> on|off | grant <player> <permission> | conn <player>");
        }
    }

    private Player player(String name) {
        Player player = getServer().getPlayerExact(name);
        if (player == null) throw new IllegalArgumentException("no player " + name);
        return player;
    }

    /** Plays a 440 Hz tone from the player's position, the way another plugin's audio would reach the players around them. */
    private void play(Player speaker, int frames) {
        VoicechatServerApi api = this.api;
        if (api == null) throw new IllegalStateException("Simple Voice Chat has not started");
        EntityAudioChannel channel = api.createEntityAudioChannel(UUID.randomUUID(), api.fromEntity(speaker));
        if (channel == null) throw new IllegalStateException("Simple Voice Chat gave no channel");
        Location eye = speaker.getEyeLocation();
        getLogger().info(String.format(Locale.ROOT, "VGH play %s %d channel=%s eye=%.3f,%.3f,%.3f", speaker.getName(), frames, channel.getId(),
                eye.getX(), eye.getY(), eye.getZ()));
        // Encoded off the main thread, so a long play does not show up as a lag spike in a load run.
        Thread thread = new Thread(() -> {
            List<byte[]> opus = tone(api, frames);
            long next = System.nanoTime();
            for (byte[] frame : opus) {
                channel.send(frame);
                next += FRAME_NANOS;
                LockSupport.parkNanos(next - System.nanoTime());
            }
            channel.flush();
            getLogger().info("VGH played " + speaker.getName() + " " + frames);
        }, "vgh-play");
        thread.setDaemon(true);
        thread.start();
    }

    private void fixtures(Path dir, int count) throws IOException {
        VoicechatServerApi api = this.api;
        if (api == null) throw new IllegalStateException("Simple Voice Chat has not started");
        Files.createDirectories(dir);
        List<byte[]> opus = tone(api, count);
        for (int i = 0; i < opus.size(); i++) Files.write(dir.resolve(String.format("tone-440hz-%02d.bin", i)), opus.get(i));
        getLogger().info("VGH fixtures " + opus.size() + " " + dir.toAbsolutePath());
    }

    /** Real Opus from SVC's own encoder: 48 kHz mono, 20 ms frames. */
    private static List<byte[]> tone(VoicechatServerApi api, int frames) {
        OpusEncoder encoder = api.createEncoder();
        try {
            List<byte[]> out = new ArrayList<>(frames);
            for (int f = 0; f < frames; f++) {
                short[] pcm = new short[SAMPLES];
                for (int i = 0; i < SAMPLES; i++) {
                    long n = (long) f * SAMPLES + i;
                    pcm[i] = (short) (Math.sin(2 * Math.PI * 440 * n / 48_000.0) * 0.3 * Short.MAX_VALUE);
                }
                out.add(encoder.encode(pcm));
            }
            return out;
        } finally {
            encoder.close();
        }
    }
}
