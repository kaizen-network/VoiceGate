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

    public Revocations(Path file, Clock clock) throws IOException {
        this.file = file;
        this.clock = clock;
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
        try {
            // Asked only for a page that comes back with a valid token, so reading the small file each time is fine.
            load();
        } catch (IOException e) {
            LOG.warn("Could not read {}: {}", file, e.toString());
        }
        Long at = revokedAt.get(player);
        return at != null && issuedAt <= at;
    }

    /** Voids the player's tokens issued at or before {@code at}. */
    void revoke(UUID player, long at) {
        revokedAt.merge(player, at, Math::max);
        try {
            // What another relay wrote is kept.
            load();
            prune();
            List<String> lines = revokedAt.entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).toList();
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(tmp, lines, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            // Still enforced until the relay restarts.
            LOG.warn("Could not save {}: {}", file, e.toString());
        }
    }

    /** A mark older than the token lifetime can only void tokens that have expired anyway. */
    private void prune() {
        long cutoff = clock.nowMillis() - ResumeToken.TTL_MILLIS;
        revokedAt.values().removeIf(at -> at < cutoff);
    }
}
