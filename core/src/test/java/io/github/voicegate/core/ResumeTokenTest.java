package io.github.voicegate.core;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResumeTokenTest {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final byte[] SECRET = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
    private static final long SEVEN_DAYS = 7L * 24 * 60 * 60 * 1000;

    private long now = 1_700_000_000_000L;
    private final Clock clock = () -> now;

    @Test
    void verifiesOwnToken() {
        ResumeToken tokens = new ResumeToken(SECRET, clock);
        assertEquals(Optional.of(new ResumeToken.Claim(PLAYER, now)), tokens.verify(tokens.issue(PLAYER)));
    }

    @Test
    void rejectsTampered() {
        ResumeToken tokens = new ResumeToken(SECRET, clock);
        String token = tokens.issue(PLAYER);
        // Index 0 is in the signed payload, so this exercises the HMAC check, not the decoder.
        String tampered = (token.charAt(0) == 'A' ? 'B' : 'A') + token.substring(1);
        assertTrue(tokens.verify(tampered).isEmpty());
    }

    @Test
    void rejectsExpired() {
        ResumeToken tokens = new ResumeToken(SECRET, clock);
        String token = tokens.issue(PLAYER);
        now += SEVEN_DAYS;
        assertTrue(tokens.verify(token).isPresent());
        now += 1;
        assertTrue(tokens.verify(token).isEmpty());
    }

    @Test
    void rejectsOtherSecret() {
        byte[] other = "fedcba9876543210fedcba9876543210".getBytes(StandardCharsets.US_ASCII);
        String token = new ResumeToken(other, clock).issue(PLAYER);
        assertTrue(new ResumeToken(SECRET, clock).verify(token).isEmpty());
    }

    @Test
    void rejectsMalformedWithoutThrowing() {
        ResumeToken tokens = new ResumeToken(SECRET, clock);
        String valid = tokens.issue(PLAYER);
        String payload = valid.substring(0, valid.indexOf('.'));
        for (String bad : new String[] {null, "", ".", "abc", "abc.", ".abc", "!!!.!!!", valid + ".x",
                payload.substring(4) + valid.substring(valid.indexOf('.'))}) {
            assertTrue(tokens.verify(bad).isEmpty(), String.valueOf(bad));
        }
    }

    @Test
    void rejectsShortSecret() {
        assertThrows(IllegalArgumentException.class, () -> new ResumeToken(new byte[31], clock));
    }
}
