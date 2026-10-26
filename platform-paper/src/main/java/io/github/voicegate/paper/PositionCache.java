package io.github.voicegate.paper;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Player eye positions, written by the main thread every 2 ticks and read by the audio threads, which must not touch Bukkit. */
final class PositionCache {
    record Pose(double x, double y, double z, float yaw, float pitch, String world) { }

    private volatile Map<UUID, Pose> poses = Map.of();

    /** Main thread. Replaces the whole snapshot, so readers never see half of one update. */
    void update(Map<UUID, Pose> snapshot) {
        poses = Map.copyOf(snapshot);
    }

    /** Any thread. */
    Optional<Pose> get(UUID entity) {
        return Optional.ofNullable(poses.get(entity));
    }
}
