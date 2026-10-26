package io.github.voicegate.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Wire protocol constants shared by the plugin, the relay and the page. */
public final class Protocol {
    /** Sent in every hello. */
    public static final int VERSION = 1;
    /** First byte of a heard audio frame. */
    public static final byte HEARD = 0x01;
    /** First byte of a mic audio frame. */
    public static final byte MIC = 0x02;
    /** Largest opus packet allowed (RFC 6716). */
    public static final int MAX_OPUS = 1275;

    private Protocol() { }

    static byte[] checkOpus(byte[] opus) {
        if (opus == null) throw new IllegalArgumentException("opus must not be null");
        if (opus.length > MAX_OPUS) throw new IllegalArgumentException("opus is " + opus.length + " bytes, max " + MAX_OPUS);
        return opus;
    }

    /**
     * A big-endian view of a frame, positioned after the type byte, after checking its type, header length and opus size.
     * The view is a duplicate, so the caller's position, limit and byte order stay as they were.
     */
    static ByteBuffer open(ByteBuffer frame, byte type, int header, String name) {
        ByteBuffer view = frame.duplicate().order(ByteOrder.BIG_ENDIAN);
        int length = view.remaining();
        if (length < header) throw new IllegalArgumentException(name + " is " + length + " bytes, need at least " + header);
        byte actual = view.get();
        if (actual != type) throw new IllegalArgumentException(name + " has type " + actual + ", expected " + type);
        if (length - header > MAX_OPUS) throw new IllegalArgumentException(name + " opus is " + (length - header) + " bytes, max " + MAX_OPUS);
        return view;
    }
}
