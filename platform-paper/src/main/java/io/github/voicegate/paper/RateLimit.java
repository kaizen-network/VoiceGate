package io.github.voicegate.paper;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** At most {@code max} recorded events per player in any rolling window. Main thread only. */
final class RateLimit {
    private final int max;
    private final long windowMillis;
    private final Map<UUID, Deque<Long>> events = new HashMap<>();

    RateLimit(int max, long windowMillis) {
        this.max = max;
        this.windowMillis = windowMillis;
    }

    boolean full(UUID player, long now) {
        Deque<Long> recent = events.get(player);
        if (recent == null) return false;
        while (!recent.isEmpty() && now - recent.peekFirst() >= windowMillis) recent.pollFirst();
        if (recent.isEmpty()) events.remove(player);
        return recent.size() >= max;
    }

    void record(UUID player, long now) {
        events.computeIfAbsent(player, p -> new ArrayDeque<>()).addLast(now);
    }

    void forget(UUID player) {
        events.remove(player);
    }

    void clear() {
        events.clear();
    }
}
