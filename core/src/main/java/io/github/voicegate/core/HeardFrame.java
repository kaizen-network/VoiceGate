package io.github.voicegate.core;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * Audio a player hears, backend to relay:
 * {@code 0x01 | recipient(16) | channelId(16) | sender(16) | kind(1) | flags(1) | distance f32 | x,y,z f64 | seq i64 | opus}.
 * The relay forwards it to the browser without the recipient. Empty opus ends the stream for that channel.
 *
 * @param kind 0 entity, 1 locational, 2 static
 */
public record HeardFrame(UUID recipient, UUID channelId, UUID sender, byte kind, boolean whisper,
                         float distance, double x, double y, double z, long seq, byte[] opus) {
    /** Bytes before the opus in a backend frame. */
    public static final int HEADER = 1 + 3 * Uuids.BYTES + 1 + 1 + Float.BYTES + 3 * Double.BYTES + Long.BYTES;
    private static final int KIND_OFFSET = 1 + 3 * Uuids.BYTES;
    private static final int WHISPER = 0x01;

    public HeardFrame {
        Objects.requireNonNull(recipient, "recipient");
        Objects.requireNonNull(channelId, "channelId");
        Objects.requireNonNull(sender, "sender");
        checkKind(kind);
        Protocol.checkOpus(opus);
    }

    public byte[] encodeForRelay() {
        ByteBuffer buf = ByteBuffer.allocate(HEADER + opus.length);
        buf.put(Protocol.HEARD);
        Uuids.write(buf, recipient);
        Uuids.write(buf, channelId);
        Uuids.write(buf, sender);
        buf.put(kind);
        buf.put((byte) (whisper ? WHISPER : 0));
        buf.putFloat(distance);
        buf.putDouble(x).putDouble(y).putDouble(z);
        buf.putLong(seq);
        buf.put(opus);
        return buf.array();
    }

    public static HeardFrame decodeFromBackend(ByteBuffer frame) {
        ByteBuffer buf = Protocol.open(frame, Protocol.HEARD, HEADER, "heard frame");
        UUID recipient = Uuids.read(buf);
        UUID channelId = Uuids.read(buf);
        UUID sender = Uuids.read(buf);
        byte kind = buf.get();
        boolean whisper = (buf.get() & WHISPER) != 0;
        float distance = buf.getFloat();
        double x = buf.getDouble();
        double y = buf.getDouble();
        double z = buf.getDouble();
        long seq = buf.getLong();
        byte[] opus = new byte[buf.remaining()];
        buf.get(opus);
        return new HeardFrame(recipient, channelId, sender, kind, whisper, distance, x, y, z, seq, opus);
    }

    /** The browser copy of a backend frame: the same bytes with the recipient removed, without decoding the rest. */
    public static byte[] stripRecipient(ByteBuffer frame) {
        ByteBuffer buf = Protocol.open(frame, Protocol.HEARD, HEADER, "heard frame");
        int start = buf.position() - 1;
        checkKind(buf.get(start + KIND_OFFSET));
        byte[] out = new byte[buf.limit() - start - Uuids.BYTES];
        out[0] = Protocol.HEARD;
        buf.get(start + 1 + Uuids.BYTES, out, 1, out.length - 1);
        return out;
    }

    private static void checkKind(byte kind) {
        if (kind < 0 || kind > 2) throw new IllegalArgumentException("unknown heard kind " + kind);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof HeardFrame f && recipient.equals(f.recipient) && channelId.equals(f.channelId)
                && sender.equals(f.sender) && kind == f.kind && whisper == f.whisper
                && Float.compare(distance, f.distance) == 0 && Double.compare(x, f.x) == 0
                && Double.compare(y, f.y) == 0 && Double.compare(z, f.z) == 0 && seq == f.seq
                && Arrays.equals(opus, f.opus);
    }

    @Override
    public int hashCode() {
        return 31 * Objects.hash(recipient, channelId, sender, kind, whisper, distance, x, y, z, seq) + Arrays.hashCode(opus);
    }

    @Override
    public String toString() {
        return "HeardFrame[recipient=" + recipient + ", channelId=" + channelId + ", sender=" + sender + ", kind=" + kind
                + ", whisper=" + whisper + ", distance=" + distance + ", x=" + x + ", y=" + y + ", z=" + z
                + ", seq=" + seq + ", opus=" + Arrays.toString(opus) + "]";
    }
}
