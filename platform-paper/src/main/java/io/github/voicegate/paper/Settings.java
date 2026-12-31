package io.github.voicegate.paper;

import org.bukkit.configuration.ConfigurationSection;

import java.net.URI;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** The parsed config.yml. */
record Settings(URI relayUrl, String serverName, String secret, String command, List<String> aliases,
                String pageUrl, Map<String, Map<String, String>> messages) {
    static final int MIN_SECRET = 32;

    static Settings load(ConfigurationSection config) {
        String command = config.getString("command", "").strip();
        return new Settings(
                uri(config.getString("relay-url", "")),
                config.getString("server-name", "").strip(),
                config.getString("secret", ""),
                command.isEmpty() ? "voice" : command,
                config.getStringList("aliases").stream().map(String::strip).filter(alias -> !alias.isEmpty()).toList(),
                config.getString("page-url", "https://voice.example.com").strip(),
                messages(config));
    }

    /** Every message in the server's file or in the bundled config.yml, so a key added in a later version still has its text. */
    private static Map<String, Map<String, String>> messages(ConfigurationSection config) {
        Set<String> paths = new HashSet<>();
        for (ConfigurationSection source : Arrays.asList(config, config.getDefaultSection())) {
            ConfigurationSection section = source == null ? null : source.getConfigurationSection("messages");
            if (section != null) paths.addAll(section.getKeys(true));
        }
        Map<String, Map<String, String>> messages = new HashMap<>();
        for (String path : paths) {
            int dot = path.indexOf('.');
            String full = "messages." + path;
            // Both fall back to the bundled default when the server's file lacks the path; the server's own text wins.
            if (dot > 0 && config.isString(full)) {
                messages.computeIfAbsent(path.substring(0, dot).toLowerCase(Locale.ROOT).replace('-', '_'), lang -> new HashMap<>()).put(path.substring(dot + 1), config.getString(full));
            }
        }
        messages.replaceAll((lang, texts) -> Map.copyOf(texts));
        return Map.copyOf(messages);
    }

    private static URI uri(String value) {
        try {
            URI uri = URI.create(value.strip());
            return "ws".equals(uri.getScheme()) || "wss".equals(uri.getScheme()) ? uri : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Why the plugin cannot connect, or null if it can. Never contains the secret. */
    String problem() {
        if (relayUrl == null) return "relay-url in config.yml must be a ws:// or wss:// address";
        if (serverName.isEmpty()) return "server-name in config.yml is empty; set it to this server's name on the proxy";
        if (secret.length() < MIN_SECRET) return "secret in config.yml must be at least " + MIN_SECRET + " characters, the same as on the relay";
        return null;
    }

    /** The player message in the client's language with its country ({@code pt_br}), else the language alone, else English, then the key itself. */
    String message(Locale locale, String key) {
        for (String lang : List.of(locale.toString().toLowerCase(Locale.ROOT), locale.getLanguage(), "en")) {
            String text = messages.getOrDefault(lang, Map.of()).get(key);
            if (text != null) return text;
        }
        return key;
    }

    @Override public String toString() {
        return "Settings[relayUrl=" + relayUrl + ", serverName=" + serverName + ", secret=<hidden>, command=" + command
                + ", aliases=" + aliases + ", pageUrl=" + pageUrl + "]";
    }
}
