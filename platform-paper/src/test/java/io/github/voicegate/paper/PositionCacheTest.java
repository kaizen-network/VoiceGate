package io.github.voicegate.paper;

import io.github.voicegate.paper.PositionCache.Pose;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PositionCacheTest {
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Test
    void readersSeeWholeSnapshots() {
        PositionCache cache = new PositionCache();
        Map<UUID, Pose> first = new HashMap<>();
        first.put(STEVE, new Pose(1, 2, 3, 10, 20, "world"));
        first.put(ALEX, new Pose(4, 5, 6, 30, 40, "world"));
        cache.update(first);
        // Changing the caller's map afterwards must not leak into the published snapshot.
        first.put(STEVE, new Pose(0, 0, 0, 0, 0, "nether"));

        Pose moved = new Pose(7, 8, 9, 50, 60, "world_nether");
        cache.update(Map.of(STEVE, moved));

        assertEquals(Optional.of(moved), cache.get(STEVE));
        assertEquals(Optional.empty(), cache.get(ALEX));
    }

    @Test
    void unknownEntityIsEmpty() {
        PositionCache cache = new PositionCache();
        assertEquals(Optional.empty(), cache.get(STEVE));
        cache.update(Map.of(ALEX, new Pose(1, 2, 3, 0, 0, "world")));
        assertEquals(Optional.empty(), cache.get(STEVE));
    }
}
