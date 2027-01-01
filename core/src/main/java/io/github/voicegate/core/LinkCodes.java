package io.github.voicegate.core;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/** Six digit, single use codes that link a browser session to a player. Not thread-safe: call from one thread. */
public final class LinkCodes {
    public static final long TTL_MILLIS = 5 * 60_000L;
    private static final long WINDOW_MILLIS = 60_000L;
    private static final int MAX_FAILURES = 5;

    public sealed interface Result {
        record Ok(String sessionId) implements Result { }

        record Fail(String reason) implements Result { }
    }

    private record Entry(String sessionId, long expiresAt) { }

    private final Clock clock;
    private final Random random;
    // Oldest first, which is also the order they expire in.
    private final Map<String, Entry> byCode = new LinkedHashMap<>();
    private final Map<String, String> bySession = new HashMap<>();
    private final Map<UUID, ArrayDeque<Long>> failures = new HashMap<>();

    public LinkCodes(Clock clock, Random random) {
        this.clock = clock;
        this.random = random;
    }

    public String create(String sessionId) {
        long now = clock.nowMillis();
        prune(now);
        String old = bySession.get(sessionId);
        // An expired one stays until it is pruned, so a player who types it late hears "expired" and not "wrong".
        if (old != null && now <= byCode.get(old).expiresAt()) dropSession(sessionId);
        String code;
        do {
            // Not the machine's locale, which may have digits of its own that nobody can type in the game.
            code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        } while (byCode.containsKey(code));
        byCode.put(code, new Entry(sessionId, now + TTL_MILLIS));
        bySession.put(sessionId, code);
        return code;
    }

    public Result redeem(UUID player, String code) {
        long now = clock.nowMillis();
        prune(now);
        failures.values().removeIf(q -> {
            while (!q.isEmpty() && now - q.peekFirst() >= WINDOW_MILLIS) q.removeFirst();
            return q.isEmpty();
        });
        ArrayDeque<Long> recent = failures.get(player);
        // A limited attempt is not recorded, so retrying while limited does not extend the window.
        if (recent != null && recent.size() >= MAX_FAILURES) return new Result.Fail("limited");
        Entry entry = byCode.get(code);
        String reason = entry == null ? "wrong" : now > entry.expiresAt() ? "expired" : null;
        if (reason != null) {
            failures.computeIfAbsent(player, k -> new ArrayDeque<>()).addLast(now);
            return new Result.Fail(reason);
        }
        dropSession(entry.sessionId());
        return new Result.Ok(entry.sessionId());
    }

    public void dropSession(String sessionId) {
        String code = bySession.remove(sessionId);
        if (code != null) byCode.remove(code);
    }

    private void prune(long now) {
        Iterator<Map.Entry<String, Entry>> it = byCode.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Entry> e = it.next();
            // Kept one extra TTL past expiry so a late attempt hears "expired" instead of "wrong".
            if (now <= e.getValue().expiresAt() + TTL_MILLIS) break;
            it.remove();
            bySession.remove(e.getValue().sessionId(), e.getKey());
        }
    }
}
