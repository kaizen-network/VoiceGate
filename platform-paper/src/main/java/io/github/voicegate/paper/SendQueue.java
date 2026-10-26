package io.github.voicegate.paper;

import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * One connection's outgoing frames, safe to use from any thread. The JDK socket allows one send at a time, so frames wait here. Audio and poses (resent every few ticks anyway) are dropped once only the reserve is left, so a stall never crowds out control messages. Control is never dropped: if even the reserve is full, the connection is failed instead, so it restarts clean. Sends run on {@code executor}, never on the caller's thread, which may be the main thread or SVC's network thread.
 */
final class SendQueue {
    private final WebSocket ws;
    private final int capacity;
    private final int reserve;
    private final Executor executor;
    private final Consumer<Throwable> onFailure;
    // Guarded by this.
    private final ArrayDeque<Object> queue = new ArrayDeque<>();
    private boolean sending;
    private boolean stopped;

    SendQueue(WebSocket ws, int capacity, int reserve, Executor executor, Consumer<Throwable> onFailure) {
        this.ws = ws;
        this.capacity = capacity;
        this.reserve = reserve;
        this.executor = executor;
        this.onFailure = onFailure;
    }

    void text(String msg) {
        offer(msg, true);
    }

    /** A text message that may be dropped like audio. */
    void droppable(String msg) {
        offer(msg, false);
    }

    void audio(byte[] frame) {
        offer(ByteBuffer.wrap(frame), false);
    }

    /** Drops what is waiting and sends nothing more. */
    synchronized void stop() {
        stopped = true;
        queue.clear();
    }

    private void offer(Object frame, boolean control) {
        boolean full;
        synchronized (this) {
            if (stopped) return;
            full = queue.size() >= (control ? capacity : capacity - reserve);
            if (full && !control) return;
            if (!full) {
                queue.add(frame);
                if (sending) return;
                sending = true;
            }
        }
        if (full) fail(new IllegalStateException("the relay is not keeping up"));
        else run(this::pump);
    }

    private void run(Runnable task) {
        try {
            executor.execute(task);
        } catch (RejectedExecutionException closed) {
            stop();
        }
    }

    private void pump() {
        while (true) {
            Object next;
            synchronized (this) {
                next = stopped ? null : queue.poll();
                if (next == null) {
                    sending = false;
                    return;
                }
            }
            CompletableFuture<WebSocket> sent;
            try {
                sent = next instanceof String s ? ws.sendText(s, true) : ws.sendBinary((ByteBuffer) next, true);
            } catch (RuntimeException e) {
                fail(e);
                return;
            }
            if (!sent.isDone()) {
                sent.whenComplete((w, error) -> {
                    if (error != null) fail(error);
                    else run(this::pump);
                });
                return;
            }
            if (sent.isCompletedExceptionally()) {
                fail(new IllegalStateException("send failed"));
                return;
            }
        }
    }

    private void fail(Throwable error) {
        stop();
        onFailure.accept(error);
    }
}
