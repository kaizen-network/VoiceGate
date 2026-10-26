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
 * Not thread-safe: called from the hub thread only, like {@link Hub}.
 */
public final class Revocations {
    private static final Logger LOG = LoggerFactory.getLogger(Revocations.class);

    private final Path file;
    private final Clock clock;
    private final Map<UUID, Long> revokedAt = new HashMap<>();

    /** Loads the file if it exists; lines that do not parse are skipped. */
    public Revocations(Path file, Clock clock) throws IOException {
        this.file = file;
        this.clock = clock;
        if (!Files.exists(file)) return;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String[] parts = line.strip().split(" ");
            if (parts.length != 2) continue;
            try {
                revokedAt.put(UUID.fromString(parts[0]), Long.parseLong(parts[1]));
            } catch (IllegalArgumentException ignored) {
                // A hand-edited or cut-off line; the rest of the file still counts.
            }
        }
        prune();
    }

    boolean isRevoked(UUID player, long issuedAt) {
        Long at = revokedAt.get(player);
        return at != null && issuedAt <= at;
    }

    /** Voids the player's tokens issued at or before {@code at}. */
    void revoke(UUID player, long at) {
        revokedAt.merge(player, at, Math::max);
        prune();
        List<String> lines = revokedAt.entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).toList();
        try {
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
