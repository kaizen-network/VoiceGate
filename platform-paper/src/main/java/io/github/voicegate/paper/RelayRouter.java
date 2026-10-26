package io.github.voicegate.paper;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Hands what the relay sends to the handlers each feature registers. Unknown message types are ignored. */
final class RelayRouter {
    private final Executor mainThread;
    private final Map<String, Consumer<JsonObject>> handlers = new ConcurrentHashMap<>();
    private final List<Runnable> welcomeHandlers = new CopyOnWriteArrayList<>();
    private volatile Consumer<ByteBuffer> binaryHandler = frame -> { };

    RelayRouter(Executor mainThread) {
        this.mainThread = mainThread;
    }

    /** Runs {@code handler} on the main thread for each text message with this {@code "t"}. */
    void on(String type, Consumer<JsonObject> handler) {
        handlers.put(type, handler);
    }

    /** Runs {@code handler} on the main thread after each welcome, to resend what the relay lost on reconnect. */
    void onWelcome(Runnable handler) {
        welcomeHandlers.add(handler);
    }

    /** Runs {@code handler} on the relay client's thread for every binary frame; audio must not wait for the main thread. */
    void onBinary(Consumer<ByteBuffer> handler) {
        binaryHandler = handler;
    }

    void text(JsonObject msg) {
        JsonElement type = msg.get("t");
        Consumer<JsonObject> handler = type != null && type.isJsonPrimitive() ? handlers.get(type.getAsString()) : null;
        if (handler != null) mainThread.execute(() -> handler.accept(msg));
    }

    void binary(ByteBuffer frame) {
        binaryHandler.accept(frame);
    }

    void welcome() {
        mainThread.execute(() -> welcomeHandlers.forEach(Runnable::run));
    }
}
