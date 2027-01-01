package io.github.voicegate.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LinkCodesTest {
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final LinkCodes.Result WRONG = new LinkCodes.Result.Fail("wrong");
    private static final LinkCodes.Result EXPIRED = new LinkCodes.Result.Fail("expired");
    private static final LinkCodes.Result LIMITED = new LinkCodes.Result.Fail("limited");

    private long now = 1_700_000_000_000L;
    private final Clock clock = () -> now;

    private LinkCodes codes() {
        return new LinkCodes(clock, new Random(42));
    }

    /** Hands out the given values from nextInt(bound), so tests can force leading zeros and collisions. */
    private static Random fixed(Integer... values) {
        ArrayDeque<Integer> queue = new ArrayDeque<>(List.of(values));
        return new Random() {
            @Override
            public int nextInt(int bound) {
                return queue.remove();
            }
        };
    }

    /** A six digit code that is not the given one. */
    private static String other(String code) {
        return code.equals("000000") ? "000001" : "000000";
    }

    @Test
    void redeemOnce() {
        LinkCodes codes = codes();
        String code = codes.create("s1");
        assertEquals(new LinkCodes.Result.Ok("s1"), codes.redeem(STEVE, code));
        assertEquals(WRONG, codes.redeem(STEVE, code));
    }

    @Test
    void expiresAfterFiveMinutes() {
        LinkCodes codes = codes();
        String a = codes.create("s1");
        String b = codes.create("s2");
        now += LinkCodes.TTL_MILLIS;
        assertEquals(new LinkCodes.Result.Ok("s1"), codes.redeem(STEVE, a));
        now += 1;
        assertEquals(EXPIRED, codes.redeem(STEVE, b));
    }

    @Test
    void newCodeReplacesOld() {
        LinkCodes codes = codes();
        String old = codes.create("s1");
        String fresh = codes.create("s1");
        assertNotEquals(old, fresh);
        assertEquals(WRONG, codes.redeem(STEVE, old));
        assertEquals(new LinkCodes.Result.Ok("s1"), codes.redeem(STEVE, fresh));
    }

    @Test
    void sixthAttemptInAMinuteIsLimited() {
        LinkCodes codes = codes();
        String code = codes.create("s1");
        for (int i = 0; i < 5; i++) {
            assertEquals(WRONG, codes.redeem(STEVE, other(code)));
        }
        assertEquals(LIMITED, codes.redeem(STEVE, code));
        now += 59_999;
        assertEquals(LIMITED, codes.redeem(STEVE, code));
        now += 1;
        assertEquals(new LinkCodes.Result.Ok("s1"), codes.redeem(STEVE, code));
    }

    @Test
    void limitIsPerPlayer() {
        LinkCodes codes = codes();
        String code = codes.create("s1");
        for (int i = 0; i < 5; i++) {
            codes.redeem(STEVE, other(code));
        }
        assertEquals(new LinkCodes.Result.Ok("s1"), codes.redeem(ALEX, code));
    }

    @Test
    void expiredAttemptsCountTowardTheLimit() {
        LinkCodes codes = codes();
        String stale = codes.create("s1");
        now += LinkCodes.TTL_MILLIS + 1;
        String live = codes.create("s2");
        for (int i = 0; i < 5; i++) {
            assertEquals(EXPIRED, codes.redeem(STEVE, stale));
        }
        assertEquals(LIMITED, codes.redeem(STEVE, live));
    }

    @Test
    void renewedCodeLeavesTheOldOneExpired() {
        LinkCodes codes = codes();
        String old = codes.create("s1");
        now += LinkCodes.TTL_MILLIS + 1;
        String fresh = codes.create("s1");
        assertEquals(EXPIRED, codes.redeem(STEVE, old));
        now += LinkCodes.TTL_MILLIS;
        codes.create("s2");
        assertEquals(new LinkCodes.Result.Ok("s1"), codes.redeem(STEVE, fresh), "forgetting the old code leaves the new one");
    }

    @Test
    void pruneKeepsYoungerCodes() {
        LinkCodes codes = codes();
        String old = codes.create("s1");
        now += LinkCodes.TTL_MILLIS;
        String young = codes.create("s2");
        now += LinkCodes.TTL_MILLIS + 1;
        assertEquals(WRONG, codes.redeem(STEVE, old), "forgotten one lifetime after it expired");
        assertEquals(EXPIRED, codes.redeem(STEVE, young));
    }

    @Test
    void codesAreSixDigits() {
        LinkCodes codes = new LinkCodes(clock, fixed(7, 999_999));
        assertEquals("000007", codes.create("s1"));
        assertEquals("999999", codes.create("s2"));
        LinkCodes seeded = codes();
        for (int i = 0; i < 1000; i++) {
            assertTrue(seeded.create("s" + i).matches("\\d{6}"));
        }
    }

    @Test
    void codesUseTheSameDigitsInEveryLocale() {
        Locale before = Locale.getDefault();
        try {
            // Arabic has digits of its own, which the game does not take as a code.
            Locale.setDefault(Locale.forLanguageTag("ar-EG"));
            assertEquals("000007", new LinkCodes(clock, fixed(7)).create("s1"));
        } finally {
            Locale.setDefault(before);
        }
    }

    @Test
    void codesAreUniqueAmongLiveCodes() {
        LinkCodes codes = new LinkCodes(clock, fixed(123_456, 123_456, 654_321));
        assertEquals("123456", codes.create("s1"));
        assertEquals("654321", codes.create("s2"));
    }

    @Test
    void dropSessionRemovesItsCode() {
        LinkCodes codes = codes();
        String code = codes.create("s1");
        codes.dropSession("s1");
        assertEquals(WRONG, codes.redeem(STEVE, code));
    }
}
