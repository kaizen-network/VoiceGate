package io.github.voicegate.paper;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

import java.util.UUID;
import java.util.function.Predicate;

/** {@code %voicegate_connected%}, since Simple Voice Chat's own placeholders only know the mod. Load this class only when PlaceholderAPI is there. */
final class Placeholders extends PlaceholderExpansion {
    private final String version;
    private final Predicate<UUID> connected;

    /** @param connected may be asked from any thread, because nametag plugins fill in placeholders away from the main one */
    Placeholders(String version, Predicate<UUID> connected) {
        this.version = version;
        this.connected = connected;
    }

    @Override public String getIdentifier() {
        return "voicegate";
    }

    @Override public String getAuthor() {
        return "Kaizen Network";
    }

    @Override public String getVersion() {
        return version;
    }

    /** Otherwise {@code /papi reload} would remove it. */
    @Override public boolean persist() {
        return true;
    }

    @Override public String onRequest(OfflinePlayer player, String name) {
        if (!name.equalsIgnoreCase("connected")) return null;
        return String.valueOf(player != null && connected.test(player.getUniqueId()));
    }
}
