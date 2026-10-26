package io.github.voicegate.relay;

/** A game server connected to the relay, after its secret was checked. */
public interface BackendLink {
    String server();

    void sendText(String json);

    void sendBinary(byte[] frame);

    void close(int code);
}
