package io.github.voicegate.relay;

import io.github.voicegate.core.Clock;
import io.github.voicegate.core.ResumeToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Per player, the time at or before which resume tokens no longer count. Kept in a file so an unlink still holds after a restart.
 * During an update the old and the new container share that file for a moment, so it is read again before each use.
 * Not thread-safe: called from the hub thread only, like {@link Hub}.
 */
public final class Revocations {
    private static final Logger LOG = LoggerFactory.getLogger(Revocations.class);

    private final Path file;
    private final Clock clock;
    private final Map<UUID, Long> revokedAt = new HashMap<>();
    // Its own name for every relay, so two that share the folder during an update never write the same temporary file.
    private final Path temporary;
    /** True while the last save failed. */
    private boolean unsaved;

    public Revocations(Path file, Clock clock) throws IOException {
        this.file = file;
        this.clock = clock;
        this.temporary = file.resolveSibling(file.getFileName() + "." + UUID.randomUUID() + ".tmp");
        int skipped = load();
        if (skipped > 0) LOG.warn("Skipped {} damaged lines in {}", skipped, file);
        prune();
    }

    /** Adds what the file holds, if it exists, and returns how many damaged lines it skipped. */
    private int load() throws IOException {
        int skipped = 0;
        if (!Files.exists(file)) return skipped;
        // The file is plain ASCII. Unlike UTF-8, this charset cannot fail on a damaged byte and keep the relay from starting.
        for (String line : Files.readAllLines(file, StandardCharsets.ISO_8859_1)) {
            String[] parts = line.strip().split(" ");
            try {
                if (parts.length != 2) throw new IllegalArgumentException();
                revokedAt.merge(UUID.fromString(parts[0]), Long.parseLong(parts[1]), Math::max);
            } catch (IllegalArgumentException damaged) {
                if (!line.isBlank()) skipped++;
            }
        }
        return skipped;
    }

    boolean isRevoked(UUID player, long issuedAt) {
        // Asked only for a page that comes back with a valid token, so reading the small file each time is fine.
        if (unsaved) {
            // Saving reads the file too.
            save();
        } else {
            try {
                load();
            } catch (IOException e) {
                LOG.warn("Could not read {}: {}", file, e.toString());
            }
        }
        Long at = revokedAt.get(player);
        return at != null && issuedAt <= at;
    }

    /** Voids the player's tokens issued at or before {@code at}. */
    void revoke(UUID player, long at) {
        revokedAt.merge(player, at, Math::max);
        save();
    }

    /** Writes every mark to the file. If that fails, the marks still count while the relay runs, and the next use tries again. */
    private void save() {
        try {
            // What another relay wrote is kept.
            load();
            prune();
            List<String> lines = revokedAt.entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).toList();
            Files.write(temporary, lines, StandardCharsets.UTF_8);
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            if (unsaved) LOG.info("Saved {} again", file);
            unsaved = false;
        } catch (IOException e) {
            // Once per outage, not for every page that comes back.
            if (!unsaved) LOG.warn("Could not save {}. Unlinks since the last save are lost if the relay restarts before this works again: {}", file, e.toString());
            unsaved = true;
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
                // Nothing more to do about it here.
            }
        }
    }

    /** A mark older than the token lifetime can only void tokens that have expired anyway. */
    private void prune() {
        long cutoff = clock.nowMillis() - ResumeToken.TTL_MILLIS;
        revokedAt.values().removeIf(at -> at < cutoff);
    }
}
