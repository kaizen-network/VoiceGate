package io.github.voicegate.core;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameCodecTest {
    private static final UUID RECIPIENT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID CHANNEL = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID SENDER = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final UUID PLAYER = UUID.fromString("01020304-0506-0708-090a-0b0c0d0e0f10");
    private static final int HEARD_HEADER = 87;
    private static final int MIC_RELAY_HEADER = 18;

    private static HeardFrame heard(byte[] opus) {
        return new HeardFrame(RECIPIENT, CHANNEL, SENDER, (byte) 1, true, 32.5f, 10.25, -64.0, 1e6, 42L, opus);
    }

    private static ByteBuffer wrap(byte[] bytes) {
        return ByteBuffer.wrap(bytes);
    }

    /** The bytes placed in the middle of a larger little-endian buffer, to prove decoders use their own view. */
    private static ByteBuffer awkward(byte[] bytes) {
        byte[] padded = new byte[bytes.length + 10];
        System.arraycopy(bytes, 0, padded, 5, bytes.length);
        ByteBuffer buf = ByteBuffer.wrap(padded).order(ByteOrder.LITTLE_ENDIAN);
        buf.position(5).limit(5 + bytes.length);
        return buf;
    }

    private static void assertUntouched(ByteBuffer buf, int length) {
        assertEquals(5, buf.position());
        assertEquals(5 + length, buf.limit());
        assertEquals(ByteOrder.LITTLE_ENDIAN, buf.order());
    }

    private static byte[] browserMic(int flags, int opusLength) {
        byte[] frame = new byte[2 + opusLength];
        frame[0] = Protocol.MIC;
        frame[1] = (byte) flags;
        for (int i = 2; i < frame.length; i++) frame[i] = (byte) i;
        return frame;
    }

    @Test
    void protocolConstants() {
        assertEquals(1, Protocol.VERSION);
        assertEquals(0x01, Protocol.HEARD);
        assertEquals(0x02, Protocol.MIC);
        assertEquals(1275, Protocol.MAX_OPUS);
    }

    @Test
    void heardRoundTrip() {
        HeardFrame frame = heard(new byte[] {7, 8, 9});
        byte[] encoded = frame.encodeForRelay();
        assertEquals(HEARD_HEADER + 3, encoded.length);
        assertEquals(frame, HeardFrame.decodeFromBackend(wrap(encoded)));
    }

    @Test
    void heardEncodingMatchesWireLayout() {
        HeardFrame frame = new HeardFrame(PLAYER, CHANNEL, SENDER, (byte) 2, true, 1.5f, 2.0, 3.0, 4.0, 42L, new byte[] {9});
        ByteBuffer expected = ByteBuffer.allocate(HEARD_HEADER + 1);
        expected.put((byte) 0x01);
        for (int i = 1; i <= 16; i++) expected.put((byte) i);
        expected.put(new byte[15]).put((byte) 2);
        expected.put(new byte[15]).put((byte) 3);
        expected.put((byte) 2).put((byte) 1);
        expected.put(new byte[] {0x3F, (byte) 0xC0, 0, 0});
        expected.put(new byte[] {0x40, 0, 0, 0, 0, 0, 0, 0});
        expected.put(new byte[] {0x40, 0x08, 0, 0, 0, 0, 0, 0});
        expected.put(new byte[] {0x40, 0x10, 0, 0, 0, 0, 0, 0});
        expected.put(new byte[] {0, 0, 0, 0, 0, 0, 0, 0x2A});
        expected.put((byte) 9);
        assertArrayEquals(expected.array(), frame.encodeForRelay());
    }

    @Test
    void decodeFromBackendLeavesCallerBufferAlone() {
        HeardFrame frame = heard(new byte[] {1, 2});
        byte[] encoded = frame.encodeForRelay();
        ByteBuffer buf = awkward(encoded);
        assertEquals(frame, HeardFrame.decodeFromBackend(buf));
        assertUntouched(buf, encoded.length);
    }

    @Test
    void stripRecipientRemovesSixteenBytes() {
        byte[] encoded = heard(new byte[] {7, 8, 9}).encodeForRelay();
        byte[] stripped = HeardFrame.stripRecipient(wrap(encoded));
        assertEquals(encoded.length - 16, stripped.length);
        assertEquals(Protocol.HEARD, stripped[0]);
        assertEquals(SENDER, Uuids.read(ByteBuffer.wrap(stripped, 17, 16)));

        byte[] expected = new byte[encoded.length - 16];
        expected[0] = encoded[0];
        System.arraycopy(encoded, 17, expected, 1, encoded.length - 17);
        assertArrayEquals(expected, stripped);
    }

    @Test
    void stripRecipientLeavesCallerBufferAlone() {
        byte[] encoded = heard(new byte[] {7}).encodeForRelay();
        ByteBuffer buf = awkward(encoded);
        assertArrayEquals(HeardFrame.stripRecipient(wrap(encoded)), HeardFrame.stripRecipient(buf));
        assertUntouched(buf, encoded.length);
    }

    @Test
    void emptyOpusIsEndOfStream() {
        HeardFrame frame = heard(new byte[0]);
        byte[] encoded = frame.encodeForRelay();
        assertEquals(HEARD_HEADER, encoded.length);
        assertEquals(frame, HeardFrame.decodeFromBackend(wrap(encoded)));
        assertEquals(HEARD_HEADER - 16, HeardFrame.stripRecipient(wrap(encoded)).length);
    }

    @Test
    void micBrowserToBackendInsertsUuid() {
        byte[] browser = browserMic(0x01, 3);
        byte[] out = MicFrame.browserToBackend(PLAYER, wrap(browser));
        assertEquals(MIC_RELAY_HEADER + 3, out.length);
        assertEquals(0x02, out[0]);
        for (int i = 1; i <= 16; i++) assertEquals(i, out[i]);
        assertEquals(0x01, out[17]);
        assertArrayEquals(Arrays.copyOfRange(browser, 2, browser.length), Arrays.copyOfRange(out, 18, out.length));

        MicFrame decoded = MicFrame.decodeFromRelay(wrap(out));
        assertEquals(new MicFrame(PLAYER, true, false, Arrays.copyOfRange(browser, 2, browser.length)), decoded);
    }

    @Test
    void micPathsLeaveCallerBufferAlone() {
        byte[] browser = browserMic(0x00, 2);
        ByteBuffer in = awkward(browser);
        byte[] out = MicFrame.browserToBackend(PLAYER, in);
        assertUntouched(in, browser.length);

        ByteBuffer relay = awkward(out);
        assertEquals(new MicFrame(PLAYER, false, false, new byte[] {2, 3}), MicFrame.decodeFromRelay(relay));
        assertUntouched(relay, out.length);
    }

    @Test
    void endOfSpeechHasNoOpus() {
        byte[] out = MicFrame.browserToBackend(PLAYER, wrap(browserMic(0x02, 0)));
        MicFrame decoded = MicFrame.decodeFromRelay(wrap(out));
        assertTrue(decoded.end());
        assertFalse(decoded.whisper());
        assertEquals(0, decoded.opus().length);

        assertThrows(IllegalArgumentException.class, () -> new MicFrame(PLAYER, false, true, new byte[1]));
        assertThrows(IllegalArgumentException.class, () -> MicFrame.browserToBackend(PLAYER, wrap(browserMic(0x02, 1))));
        byte[] relayWithOpus = Arrays.copyOf(out, out.length + 1);
        assertThrows(IllegalArgumentException.class, () -> MicFrame.decodeFromRelay(wrap(relayWithOpus)));
    }

    @Test
    void rejectsOversizeOpus() {
        byte[] max = new byte[Protocol.MAX_OPUS];
        byte[] over = new byte[Protocol.MAX_OPUS + 1];
        assertThrows(IllegalArgumentException.class, () -> heard(over));
        assertThrows(IllegalArgumentException.class, () -> new MicFrame(PLAYER, false, false, over));

        byte[] heardMax = heard(max).encodeForRelay();
        byte[] heardOver = Arrays.copyOf(heardMax, heardMax.length + 1);
        assertEquals(Protocol.MAX_OPUS, HeardFrame.decodeFromBackend(wrap(heardMax)).opus().length);
        assertEquals(heardMax.length - 16, HeardFrame.stripRecipient(wrap(heardMax)).length);
        assertThrows(IllegalArgumentException.class, () -> HeardFrame.decodeFromBackend(wrap(heardOver)));
        assertThrows(IllegalArgumentException.class, () -> HeardFrame.stripRecipient(wrap(heardOver)));

        byte[] micMax = MicFrame.browserToBackend(PLAYER, wrap(browserMic(0, Protocol.MAX_OPUS)));
        byte[] micOver = Arrays.copyOf(micMax, micMax.length + 1);
        assertEquals(Protocol.MAX_OPUS, MicFrame.decodeFromRelay(wrap(micMax)).opus().length);
        assertThrows(IllegalArgumentException.class, () -> MicFrame.browserToBackend(PLAYER, wrap(browserMic(0, Protocol.MAX_OPUS + 1))));
        assertThrows(IllegalArgumentException.class, () -> MicFrame.decodeFromRelay(wrap(micOver)));
    }

    @Test
    void rejectsTruncatedFrames() {
        byte[] heardHeader = Arrays.copyOf(heard(new byte[0]).encodeForRelay(), HEARD_HEADER - 1);
        assertThrows(IllegalArgumentException.class, () -> HeardFrame.decodeFromBackend(wrap(heardHeader)));
        assertThrows(IllegalArgumentException.class, () -> HeardFrame.stripRecipient(wrap(heardHeader)));
        assertThrows(IllegalArgumentException.class, () -> MicFrame.browserToBackend(PLAYER, wrap(new byte[] {Protocol.MIC})));
        byte[] micHeader = Arrays.copyOf(MicFrame.browserToBackend(PLAYER, wrap(browserMic(0, 0))), MIC_RELAY_HEADER - 1);
        assertThrows(IllegalArgumentException.class, () -> MicFrame.decodeFromRelay(wrap(micHeader)));
        assertThrows(IllegalArgumentException.class, () -> MicFrame.browserToBackend(PLAYER, wrap(new byte[0])));
    }

    @Test
    void rejectsWrongTypeByte() {
        byte[] heardWrong = heard(new byte[] {1}).encodeForRelay();
        heardWrong[0] = Protocol.MIC;
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> HeardFrame.decodeFromBackend(wrap(heardWrong)));
        assertTrue(e.getMessage().contains("type"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> HeardFrame.stripRecipient(wrap(heardWrong)));

        byte[] browserWrong = browserMic(0, 1);
        browserWrong[0] = Protocol.HEARD;
        assertThrows(IllegalArgumentException.class, () -> MicFrame.browserToBackend(PLAYER, wrap(browserWrong)));
        byte[] relayWrong = MicFrame.browserToBackend(PLAYER, wrap(browserMic(0, 1)));
        relayWrong[0] = Protocol.HEARD;
        assertThrows(IllegalArgumentException.class, () -> MicFrame.decodeFromRelay(wrap(relayWrong)));
    }

    @Test
    void rejectsUnknownKind() {
        assertThrows(IllegalArgumentException.class, () -> new HeardFrame(RECIPIENT, CHANNEL, SENDER, (byte) 3, false, 0f, 0, 0, 0, 0, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new HeardFrame(RECIPIENT, CHANNEL, SENDER, (byte) -1, false, 0f, 0, 0, 0, 0, new byte[0]));
        byte[] encoded = heard(new byte[] {1}).encodeForRelay();
        encoded[49] = 3;
        assertThrows(IllegalArgumentException.class, () -> HeardFrame.decodeFromBackend(wrap(encoded)));
        assertThrows(IllegalArgumentException.class, () -> HeardFrame.stripRecipient(wrap(encoded)));
    }

    @Test
    void recordsCompareOpusByContent() {
        assertEquals(heard(new byte[] {1, 2}), heard(new byte[] {1, 2}));
        assertEquals(heard(new byte[] {1, 2}).hashCode(), heard(new byte[] {1, 2}).hashCode());
        assertFalse(heard(new byte[] {1, 2}).equals(heard(new byte[] {1, 3})));
        // Audio must not end up in a log line, so the text gives the size only.
        assertTrue(heard(new byte[] {1, 2}).toString().endsWith("opusBytes=2]"));

        assertEquals(new MicFrame(PLAYER, true, false, new byte[] {5}), new MicFrame(PLAYER, true, false, new byte[] {5}));
        assertEquals(new MicFrame(PLAYER, true, false, new byte[] {5}).hashCode(), new MicFrame(PLAYER, true, false, new byte[] {5}).hashCode());
        assertFalse(new MicFrame(PLAYER, true, false, new byte[] {5}).equals(new MicFrame(PLAYER, true, false, new byte[] {6})));
        assertTrue(new MicFrame(PLAYER, true, false, new byte[] {5}).toString().endsWith("opusBytes=1]"));
    }
}
