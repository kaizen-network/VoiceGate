package io.github.voicegate.relay;

/** A browser page connected to the relay. */
public interface BrowserLink {
    /** Unique per connection; also the link code session id. */
    String id();

    void sendText(String json);

    void sendBinary(byte[] frame);

    void close(int code);
}
