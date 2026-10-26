package io.github.voicegate.core;

import java.nio.ByteBuffer;
import java.util.UUID;

/** UUIDs on the wire: 16 bytes, most significant long first. The buffer must be big-endian (the ByteBuffer default). */
public final class Uuids {
    public static final int BYTES = 16;

    private Uuids() { }

    public static void write(ByteBuffer buf, UUID id) {
        buf.putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
    }

    public static UUID read(ByteBuffer buf) {
        return new UUID(buf.getLong(), buf.getLong());
    }
}
