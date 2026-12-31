package io.github.voicegate.relay;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The page's language files with the owner's own on top, and the owner's icon, logo and CSS from {@code DATA_DIR/page}.
 * Read once at startup. A file that cannot be used is skipped with a warning, so a typo never keeps voice from starting.
 */
final class PageFiles {
    record Asset(String type, byte[] body) { }

    private static final Logger LOG = LoggerFactory.getLogger(PageFiles.class);
    private static final int MAX_BYTES = 1024 * 1024;
    private static final Pattern LANGUAGE = Pattern.compile("[a-z]{2,3}(-[a-z0-9]{2,8}){0,2}");
    private static final Map<String, String> IMAGE_TYPES = new TreeMap<>(Map.of(
            "svg", "image/svg+xml", "png", "image/png", "webp", "image/webp", "ico", "image/x-icon", "jpg", "image/jpeg"));

    private final Map<String, Asset> assets = new HashMap<>();
    private final Map<String, JsonObject> languages = new TreeMap<>();
    private String icon;
    private String logo;
    private String css;

    static PageFiles load(Path webRoot, Path custom) {
        PageFiles files = new PageFiles();
        files.languages(webRoot.resolve("lang"));
        files.languages(custom.resolve("lang"));
        files.languages.forEach((code, texts) ->
                files.assets.put("/lang/" + code + ".json", new Asset("application/json", texts.toString().getBytes(StandardCharsets.UTF_8))));
        files.icon = files.image(custom, "icon");
        files.logo = files.image(custom, "logo");
        files.css = files.add(custom.resolve("custom.css"), "text/css");
        return files;
    }

    /** What to serve, by path. */
    Map<String, Asset> assets() {
        return assets;
    }

    /** Path of the owner's tab icon, or null. */
    String icon() {
        return icon;
    }

    /** Path of the owner's logo, or null. */
    String logo() {
        return logo;
    }

    /** Path of the owner's stylesheet, or null. */
    String css() {
        return css;
    }

    boolean hasLanguage(String code) {
        return languages.containsKey(code);
    }

    /** {@code [{code, name}]} for the page's language list. */
    JsonArray languageList() {
        JsonArray list = new JsonArray();
        languages.forEach((code, texts) -> {
            JsonObject entry = new JsonObject();
            entry.addProperty("code", code);
            String name = Hub.str(texts, "languageName");
            entry.addProperty("name", name == null || name.isBlank() ? code : name);
            list.add(entry);
        });
        return list;
    }

    private void languages(Path dir) {
        if (!Files.isDirectory(dir)) return;
        List<Path> found;
        try (Stream<Path> entries = Files.list(dir)) {
            found = entries.filter(file -> file.getFileName().toString().endsWith(".json")).sorted().toList();
        } catch (IOException e) {
            LOG.warn("Skipped the language files in {}: {}", dir, e.toString());
            return;
        }
        for (Path file : found) {
            String name = file.getFileName().toString();
            String code = name.substring(0, name.length() - ".json".length());
            if (!LANGUAGE.matcher(code).matches()) {
                LOG.warn("Skipped {}: name it after the language, in lowercase, for example es.json or pt-br.json", file);
                continue;
            }
            byte[] body = read(file);
            if (body != null) merge(file, code, new String(body, StandardCharsets.UTF_8));
        }
    }

    /** Puts the file's texts over the ones already known for this language, so an owner's file may hold only what it changes. */
    private void merge(Path file, String code, String text) {
        JsonObject texts;
        try {
            // Some Windows editors put a byte order mark in front.
            JsonElement parsed = JsonParser.parseString(text.startsWith("\uFEFF") ? text.substring(1) : text);
            if (!parsed.isJsonObject()) throw new JsonParseException("it is not a JSON object");
            texts = parsed.getAsJsonObject();
        } catch (JsonParseException e) {
            LOG.warn("Skipped {}: {}", file, e.getMessage());
            return;
        }
        JsonObject known = languages.computeIfAbsent(code, c -> new JsonObject());
        for (Map.Entry<String, JsonElement> entry : texts.entrySet()) {
            if (Hub.str(texts, entry.getKey()) != null) known.add(entry.getKey(), entry.getValue());
            else LOG.warn("Skipped \"{}\" in {}: its value must be text in quotes", entry.getKey(), file);
        }
    }

    private String image(Path dir, String name) {
        for (Map.Entry<String, String> type : IMAGE_TYPES.entrySet()) {
            String path = add(dir.resolve(name + "." + type.getKey()), type.getValue());
            if (path != null) return path;
        }
        return null;
    }

    /** Serves the file under /custom/ and returns that path, or null if there is no usable file. */
    private String add(Path file, String type) {
        if (!Files.isRegularFile(file)) return null;
        byte[] body = read(file);
        if (body == null) return null;
        String path = "/custom/" + file.getFileName();
        assets.put(path, new Asset(type, body));
        return path;
    }

    private static byte[] read(Path file) {
        try {
            if (Files.size(file) <= MAX_BYTES) return Files.readAllBytes(file);
            LOG.warn("Skipped {}: it is larger than 1 MB", file);
        } catch (IOException e) {
            LOG.warn("Skipped {}: {}", file, e.toString());
        }
        return null;
    }
}
