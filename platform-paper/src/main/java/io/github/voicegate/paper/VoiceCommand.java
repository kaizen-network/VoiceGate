package io.github.voicegate.paper;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.logging.Level;

/** The player command: with no arguments it asks for the code from the page, with a code it links the browser showing it, with "unlink" it cuts that browser off. */
final class VoiceCommand implements BasicCommand {
    private static final String UNLINK = "unlink";
    private static final Set<String> FAILURES = Set.of("wrong", "expired", "limited");

    private final VoiceGatePlugin plugin;
    private final Executor mainThread;
    private final CodePrompt.Client clients;
    // Main thread only.
    private boolean dialogFailed;

    VoiceCommand(VoiceGatePlugin plugin, Executor mainThread) {
        this.plugin = plugin;
        this.mainThread = mainThread;
        PluginManager plugins = plugin.getServer().getPluginManager();
        this.clients = new CodePrompt.Client() {
            @Override public boolean bedrock(UUID player) {
                return plugins.isPluginEnabled("floodgate") && CodePrompt.Floodgate.bedrock(player);
            }

            @Override public int protocol(UUID player) {
                return plugins.isPluginEnabled("ViaVersion") ? CodePrompt.ViaVersion.protocol(player) : CodePrompt.UNKNOWN;
            }
        };
    }

    @Override public void execute(CommandSourceStack source, String[] args) {
        if (!(source.getSender() instanceof Player player)) {
            source.getSender().sendMessage(plugin.settings().message(Locale.ENGLISH, "players-only"));
            return;
        }
        if (args.length == 0) prompt(player);
        else if (args.length == 1 && args[0].equalsIgnoreCase(UNLINK)) unlink(player);
        else enter(player, String.join("", args));
    }

    @Override public Collection<String> suggest(CommandSourceStack source, String[] args) {
        return args.length == 0 || args.length == 1 && UNLINK.startsWith(args[0].toLowerCase(Locale.ROOT)) ? List.of(UNLINK) : List.of();
    }

    /** Handles the relay's answer to a link. Main thread. */
    void onLinkResult(JsonObject msg) {
        VoiceSessions.withUuid(msg, uuid -> {
            Player player = plugin.getServer().getPlayer(uuid);
            if (player == null) return;
            boolean ok = msg.get("ok") instanceof JsonElement e && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() && e.getAsBoolean();
            String reason = msg.get("reason") instanceof JsonElement r && r.isJsonPrimitive() ? r.getAsString() : "";
            tell(player, ok ? "linked" : FAILURES.contains(reason) ? reason : "unavailable");
        });
    }

    /** The relay's answer to an unlink. Main thread. */
    void onUnlinked(JsonObject msg) {
        VoiceSessions.withUuid(msg, uuid -> {
            Player player = plugin.getServer().getPlayer(uuid);
            if (player != null) tell(player, "unlinked");
        });
    }

    private void unlink(Player player) {
        // Also with the mod connected: the linked browser may be someone else's.
        if (!usable(player, true)) return;
        JsonObject msg = new JsonObject();
        msg.addProperty("t", "unlink");
        msg.addProperty("uuid", player.getUniqueId().toString());
        plugin.relay().sendText(msg);
    }

    private void prompt(Player player) {
        if (!usable(player, false)) return;
        UUID uuid = player.getUniqueId();
        CodePrompt.Kind kind = CodePrompt.choose(clients, uuid);
        player.sendMessage(promptLine(player, kind != CodePrompt.Kind.FORM));
        CodePrompt.Texts texts = new CodePrompt.Texts(text(player, "prompt-title"), text(player, "prompt-input"), text(player, "prompt-button"));
        switch (kind) {
            case FORM -> CodePrompt.Floodgate.form(uuid, texts, typed -> enterLater(uuid, typed));
            case DIALOG -> dialog(player, texts);
            // The prompt line already shows the command to type.
            case CHAT -> { }
        }
    }

    private void dialog(Player player, CodePrompt.Texts texts) {
        UUID uuid = player.getUniqueId();
        try {
            CodePrompt.dialog(player, texts, typed -> enterLater(uuid, typed));
        } catch (LinkageError | RuntimeException e) {
            // Paper's dialog API is still experimental and may change under a newer server; the prompt line already shows the command to type.
            if (!dialogFailed) plugin.getLogger().log(Level.WARNING, "Could not show the code dialog, so the chat prompt is used instead", e);
            dialogFailed = true;
        }
    }

    private void enterLater(UUID uuid, String typed) {
        mainThread.execute(() -> {
            Player player = plugin.getServer().getPlayer(uuid);
            if (player != null) enter(player, typed);
        });
    }

    /** Sends the code to the relay. Typed and screen codes both come here. */
    private void enter(Player player, String typed) {
        if (!usable(player, false)) return;
        String code = CodePrompt.code(typed);
        if (code == null) {
            tell(player, "format");
            return;
        }
        JsonObject msg = new JsonObject();
        msg.addProperty("t", "link");
        msg.addProperty("uuid", player.getUniqueId().toString());
        msg.addProperty("name", player.getName());
        msg.addProperty("code", code);
        plugin.relay().sendText(msg);
    }

    /** True if the player may link (or unlink) now; otherwise tells them why not. */
    private boolean usable(Player player, boolean withMod) {
        RelayClient relay = plugin.relay();
        Presence presence = plugin.presence();
        if (relay == null || presence == null || !relay.connected()) {
            tell(player, "unavailable");
            return false;
        }
        String state = presence.state(player.getUniqueId());
        if ("ready".equals(state) || withMod && "mod".equals(state)) return true;
        // Not reported to the relay yet, which takes a moment after joining.
        tell(player, "mod".equals(state) ? "mod" : "unavailable");
        return false;
    }

    /** The page address and the command to type; the address is clickable where the client can open links. */
    private Component promptLine(Player player, boolean clickable) {
        String url = plugin.settings().pageUrl();
        String line = text(player, "prompt");
        int at = line.indexOf("{url}");
        if (!clickable || at < 0) return Component.text(line.replace("{url}", url));
        Component link = Component.text(url).decorate(TextDecoration.UNDERLINED).clickEvent(ClickEvent.openUrl(url));
        return Component.text(line.substring(0, at)).append(link).append(Component.text(line.substring(at + "{url}".length())));
    }

    private void tell(Player player, String key) {
        player.sendMessage(Component.text(text(player, key)));
    }

    private String text(Player player, String key) {
        return plugin.settings().message(player.locale(), key).replace("{command}", plugin.settings().command());
    }
}
