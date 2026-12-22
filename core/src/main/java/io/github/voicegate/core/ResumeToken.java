package io.github.voicegate.core;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

/** Signed token that lets a browser resume as a linked player for 7 days without a new code. */
public final class ResumeToken {
    public static final long TTL_MILLIS = 7L * 24 * 60 * 60 * 1000;
    private static final int MIN_SECRET_BYTES = 32;
    private static final int PAYLOAD_BYTES = Uuids.BYTES + Long.BYTES;
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final SecretKeySpec key;
    private final Clock clock;

    /** A verified token: who it is for and when it was issued. */
    public record Claim(UUID player, long issuedAt) { }

    public ResumeToken(byte[] secret, Clock clock) {
        if (secret.length < MIN_SECRET_BYTES) {
            throw new IllegalArgumentException("secret must be at least " + MIN_SECRET_BYTES + " bytes");
        }
        this.key = new SecretKeySpec(secret, "HmacSHA256");
        this.clock = clock;
    }

    public String issue(UUID player) {
        ByteBuffer buf = ByteBuffer.allocate(PAYLOAD_BYTES);
        Uuids.write(buf, player);
        buf.putLong(clock.nowMillis() + TTL_MILLIS);
        String payload = ENCODER.encodeToString(buf.array());
        return payload + "." + ENCODER.encodeToString(sign(payload));
    }

    public Optional<Claim> verify(String token) {
        if (token == null) return Optional.empty();
        int dot = token.indexOf('.');
        if (dot < 0) return Optional.empty();
        String payload = token.substring(0, dot);
        // Compared as text, and decoded only once it is known to be ours, so nothing a stranger sends reaches the decoder.
        byte[] expected = ENCODER.encode(sign(payload));
        if (!MessageDigest.isEqual(token.substring(dot + 1).getBytes(StandardCharsets.UTF_8), expected)) return Optional.empty();
        ByteBuffer buf = ByteBuffer.wrap(DECODER.decode(payload));
        UUID player = Uuids.read(buf);
        long expiresAt = buf.getLong();
        return clock.nowMillis() > expiresAt ? Optional.empty() : Optional.of(new Claim(player, expiresAt - TTL_MILLIS));
    }

    private byte[] sign(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            // Every Java runtime must ship HmacSHA256, so this means a broken JRE.
            throw new IllegalStateException(e);
        }
    }
}
