package io.github.voicegate.paper;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import io.github.voicegate.core.Clock;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Lets web players see, join, leave and create Simple Voice Chat groups, which SVC's own commands refuse without the mod.
 * {@code setGroup} skips SVC's permission and password checks, so they are done here. Main thread only.
 * <p>
 * The API cannot read a group's password, so a password group can only be joined from the web if it was created here, where its password is kept in memory. Other password groups are listed but locked.
 */
final class GroupBridge {
    // Default true like SVC's own, see VoiceSessions.LISTEN_PERMISSION.
    static final Permission GROUPS_PERMISSION = new Permission("voicechat.groups", PermissionDefault.TRUE);
    private static final long LIMIT_WINDOW_MILLIS = 60_000;
    // SVC's builder cuts names to 16; its create screen allows passwords up to 24.
    private static final int MAX_NAME = 16;
    private static final int MAX_PASSWORD = 24;
    // Keeps a vstate far below the relay's 64 KB message limit however many groups exist.
    private static final int MAX_LISTED = 100;
    private static final Pattern CONTROL = Pattern.compile("\\p{C}");
    private static final Map<String, Group.Type> TYPES = Map.of("normal", Group.Type.NORMAL, "open", Group.Type.OPEN, "isolated", Group.Type.ISOLATED);

    private final Supplier<VoicechatServerApi> voicechat;
    private final Supplier<Collection<UUID>> online;
    private final Predicate<UUID> mayUseGroups;
    private final Predicate<UUID> deafened;
    private final Clock clock;
    private final Consumer<JsonObject> text;
    private final Set<UUID> enabled = new HashSet<>();
    private final Set<UUID> dirty = new HashSet<>();
    /** By group id, only for groups created here; never logged or sent. */
    private final Map<UUID, String> passwords = new HashMap<>();
    // Both kept across a page reload, which ends and restarts the session, and dropped when the player leaves the server.
    private final RateLimit failedJoins = new RateLimit(5, LIMIT_WINDOW_MILLIS);
    private final RateLimit creates = new RateLimit(3, LIMIT_WINDOW_MILLIS);

    /**
     * @param voicechat SVC's server API, or null while SVC has not started
     * @param online the players to count as group members
     * @param mayUseGroups whether the player has {@link #GROUPS_PERMISSION}
     * @param deafened whether the web player is deafened
     */
    GroupBridge(Supplier<VoicechatServerApi> voicechat, Supplier<Collection<UUID>> online, Predicate<UUID> mayUseGroups, Predicate<UUID> deafened,
                Clock clock, Consumer<JsonObject> text) {
        this.voicechat = voicechat;
        this.online = online;
        this.mayUseGroups = mayUseGroups;
        this.deafened = deafened;
        this.clock = clock;
        this.text = text;
    }

    void listen(RelayRouter router) {
        router.on("group", msg -> VoiceSessions.withUuid(msg, player -> onGroup(player, msg)));
        // The relay forgot what each page shows; enable is a no-op for running sessions, so it would not resend it.
        router.onWelcome(this::onGroupsChanged);
    }

    void enabled(UUID player) {
        enabled.add(player);
        dirty.add(player);
    }

    void disabled(UUID player) {
        enabled.remove(player);
        dirty.remove(player);
    }

    /** A group or a player's voice state changed, which may change any web player's list or member counts. */
    void onGroupsChanged() {
        dirty.addAll(enabled);
    }

    void onGroupRemoved(UUID group) {
        passwords.remove(group);
        onGroupsChanged();
    }

    void quit(UUID player) {
        failedJoins.forget(player);
        creates.forget(player);
    }

    void close() {
        passwords.clear();
        failedJoins.clear();
        creates.clear();
    }

    /** Sends each web player whose state may have changed one vstate. Runs after {@link VoiceSessions#tick}. */
    void tick() {
        VoicechatServerApi api = voicechat.get();
        // SVC restarting: send once it is back.
        if (dirty.isEmpty() || api == null) return;
        JsonArray groups = groupList(api);
        for (UUID player : dirty) {
            VoicechatConnection connection = api.getConnectionOf(player);
            if (connection == null) continue;
            Group group = connection.getGroup();
            JsonObject msg = new JsonObject();
            msg.addProperty("t", "vstate");
            msg.addProperty("uuid", player.toString());
            msg.addProperty("disabled", deafened.test(player));
            msg.add("group", group == null ? JsonNull.INSTANCE : idAndName(group));
            msg.add("groups", groups);
            text.accept(msg);
        }
        dirty.clear();
    }

    private void onGroup(UUID player, JsonObject msg) {
        if (!enabled.contains(player)) return;
        String reason = handle(player, msg);
        JsonObject result = new JsonObject();
        result.addProperty("t", "groupResult");
        result.addProperty("uuid", player.toString());
        result.addProperty("ok", reason == null);
        if (reason != null) result.addProperty("reason", reason);
        text.accept(result);
    }

    /** Null on success, otherwise the reason shown on the page. Every field comes from the browser, so each is checked. */
    private String handle(UUID player, JsonObject msg) {
        VoicechatServerApi api = voicechat.get();
        String op = string(msg, "op");
        if (api == null || op == null) return "unknown";
        return switch (op) {
            case "leave" -> moveTo(api, player, null);
            case "join" -> allowed(api, player) ? join(api, player, msg) : "permission";
            case "create" -> allowed(api, player) ? create(api, player, msg) : "permission";
            default -> "unknown";
        };
    }

    private String join(VoicechatServerApi api, UUID player, JsonObject msg) {
        long now = clock.nowMillis();
        // Checked before the password, so the right one does not help a guesser either.
        if (failedJoins.full(player, now)) return "limited";
        UUID id = uuid(string(msg, "id"));
        String password = password(msg);
        Group group = visible(api).filter(g -> g.getId().equals(id)).findFirst().orElse(null);
        if (group == null || password == null) return "unknown";
        if (group.hasPassword()) {
            String expected = passwords.get(group.getId());
            if (expected == null) return "password";
            if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), password.getBytes(StandardCharsets.UTF_8))) {
                failedJoins.record(player, now);
                return "password";
            }
        }
        return moveTo(api, player, group);
    }

    private String create(VoicechatServerApi api, UUID player, JsonObject msg) {
        long now = clock.nowMillis();
        if (creates.full(player, now)) return "limited";
        String name = string(msg, "name");
        if (name != null) name = name.strip();
        String password = password(msg);
        String typeName = string(msg, "type");
        Group.Type type = typeName == null ? null : TYPES.get(typeName.isEmpty() ? "normal" : typeName);
        if (name == null || name.isEmpty() || name.length() > MAX_NAME || CONTROL.matcher(name).find() || password == null || type == null) {
            return "unknown";
        }
        creates.record(player, now);
        Group group;
        try {
            group = api.groupBuilder().setName(name).setPassword(password.isEmpty() ? null : password).setType(type)
                    .setPersistent(false).setHidden(false).build();
        } catch (IllegalStateException invalidName) {
            return "unknown";
        }
        if (!password.isEmpty()) passwords.put(group.getId(), password);
        // Joining adds the built group to SVC, as SVC does for its own create.
        String reason = moveTo(api, player, group);
        // Never added, so no remove event would ever forget it.
        if (reason != null && api.getGroups().stream().noneMatch(g -> g.getId().equals(group.getId()))) passwords.remove(group.getId());
        return reason;
    }

    private String moveTo(VoicechatServerApi api, UUID player, Group group) {
        VoicechatConnection connection = api.getConnectionOf(player);
        if (connection == null) return "unknown";
        Group before = connection.getGroup();
        // SVC removes empty groups only when someone leaves, so moving straight across would leave the old one behind.
        if (group != null && before != null && !before.getId().equals(group.getId())) connection.setGroup(null);
        connection.setGroup(group);
        // Another plugin may cancel the change; a connection's group is fixed when it is fetched, so ask a fresh one.
        UUID now = groupOf(api, player);
        return (group == null ? now == null : group.getId().equals(now)) ? null : "unknown";
    }

    private JsonArray groupList(VoicechatServerApi api) {
        JsonArray list = new JsonArray();
        if (!groupsEnabled(api)) return list;
        Map<UUID, Integer> members = new HashMap<>();
        for (UUID player : online.get()) {
            UUID group = groupOf(api, player);
            if (group != null) members.merge(group, 1, Integer::sum);
        }
        Comparator<Group> fullestFirst = Comparator.<Group>comparingInt(group -> -members.getOrDefault(group.getId(), 0)).thenComparing(Group::getName);
        visible(api).sorted(fullestFirst).limit(MAX_LISTED).forEach(group -> {
            JsonObject entry = idAndName(group);
            Group.Type type = group.getType();
            entry.addProperty("type", type == Group.Type.OPEN ? "open" : type == Group.Type.ISOLATED ? "isolated" : "normal");
            entry.addProperty("password", group.hasPassword());
            entry.addProperty("joinable", !group.hasPassword() || passwords.containsKey(group.getId()));
            entry.addProperty("members", members.getOrDefault(group.getId(), 0));
            list.add(entry);
        });
        return list;
    }

    private boolean allowed(VoicechatServerApi api, UUID player) {
        return mayUseGroups.test(player) && groupsEnabled(api);
    }

    // SVC's own group packets honour this switch, but setGroup does not.
    private static boolean groupsEnabled(VoicechatServerApi api) {
        return api.getServerConfig().getBoolean("enable_groups", true);
    }

    private static Stream<Group> visible(VoicechatServerApi api) {
        return api.getGroups().stream().filter(group -> !group.isHidden());
    }

    private static UUID groupOf(VoicechatServerApi api, UUID player) {
        VoicechatConnection connection = api.getConnectionOf(player);
        Group group = connection == null ? null : connection.getGroup();
        return group == null ? null : group.getId();
    }

    private static JsonObject idAndName(Group group) {
        JsonObject entry = new JsonObject();
        entry.addProperty("id", group.getId().toString());
        entry.addProperty("name", group.getName());
        return entry;
    }

    /** Stripped, empty for none, or null when not a string, too long, or holding control characters. */
    private static String password(JsonObject msg) {
        String password = string(msg, "password");
        if (password == null) return null;
        password = password.strip();
        return password.length() > MAX_PASSWORD || CONTROL.matcher(password).find() ? null : password;
    }

    /** The field's text, empty when absent or null, or null when it is not a string. */
    private static String string(JsonObject msg, String key) {
        JsonElement value = msg.get(key);
        if (value == null || value.isJsonNull()) return "";
        return value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : null;
    }

    private static UUID uuid(String text) {
        try {
            return text == null ? null : UUID.fromString(text);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }
}
