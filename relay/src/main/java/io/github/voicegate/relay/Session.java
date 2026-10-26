package io.github.voicegate.relay;

import java.util.UUID;

/** One browser connection and the player it is bound to, if any. Mutated only by {@link Hub}. */
final class Session {
    final BrowserLink link;
    UUID player;
    final Bucket mic;
    final Bucket control;

    Session(BrowserLink link, Bucket mic, Bucket control) {
        this.link = link;
        this.mic = mic;
        this.control = control;
    }

    /** A token bucket: up to {@code burst} at once, refilled at {@code perSecond}. */
    static final class Bucket {
        private final double perMilli;
        private final double burst;
        private double tokens;
        private long last;

        Bucket(double perSecond, double burst, long now) {
            this.perMilli = perSecond / 1000;
            this.burst = burst;
            this.tokens = burst;
            this.last = now;
        }

        boolean take(long now) {
            // A clock stepping back must not drain the bucket.
            tokens = Math.min(burst, tokens + Math.max(0, now - last) * perMilli);
            last = now;
            if (tokens < 1) return false;
            tokens--;
            return true;
        }
    }
}
