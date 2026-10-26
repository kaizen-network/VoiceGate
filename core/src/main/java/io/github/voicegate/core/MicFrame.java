package io.github.voicegate.core;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * Audio a browser player speaks. Browser to relay: {@code 0x02 | flags(1) | opus}.
 * Relay to backend: {@code 0x02 | player(16) | flags(1) | opus}. An end of speech frame carries no opus.
 */
public record MicFrame(UUID player, boolean whisper, boolean end, byte[] opus) {
    /** Bytes before the opus in a browser frame. */
    public static final int BROWSER_HEADER = 2;
    /** Bytes before the opus in a relay frame. */
    public static final int RELAY_HEADER = 2 + Uuids.BYTES;
    private static final int WHISPER = 0x01;
    private static final int END = 0x02;

    public MicFrame {
        Objects.requireNonNull(player, "player");
        Protocol.checkOpus(opus);
        if (end && opus.length > 0) throw new IllegalArgumentException("end of speech frame carries " + opus.length + " opus bytes");
    }

    /** Inserts the player's UUID into a browser frame, checking it on the way. */
    public static byte[] browserToBackend(UUID player, ByteBuffer browserFrame) {
        ByteBuffer buf = Protocol.open(browserFrame, Protocol.MIC, BROWSER_HEADER, "browser mic frame");
        byte flags = buf.get();
        int opusLength = buf.remaining();
        if ((flags & END) != 0 && opusLength > 0) throw new IllegalArgumentException("end of speech frame carries " + opusLength + " opus bytes");
        ByteBuffer out = ByteBuffer.allocate(RELAY_HEADER + opusLength);
        out.put(Protocol.MIC);
        Uuids.write(out, player);
        out.put(flags);
        out.put(buf);
        return out.array();
    }

    public static MicFrame decodeFromRelay(ByteBuffer frame) {
        ByteBuffer buf = Protocol.open(frame, Protocol.MIC, RELAY_HEADER, "mic frame");
        UUID player = Uuids.read(buf);
        byte flags = buf.get();
        byte[] opus = new byte[buf.remaining()];
        buf.get(opus);
        return new MicFrame(player, (flags & WHISPER) != 0, (flags & END) != 0, opus);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof MicFrame f && player.equals(f.player) && whisper == f.whisper && end == f.end
                && Arrays.equals(opus, f.opus);
    }

    @Override
    public int hashCode() {
        return 31 * Objects.hash(player, whisper, end) + Arrays.hashCode(opus);
    }

    @Override
    public String toString() {
        return "MicFrame[player=" + player + ", whisper=" + whisper + ", end=" + end + ", opus=" + Arrays.toString(opus) + "]";
    }
}
