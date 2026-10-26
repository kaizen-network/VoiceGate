package io.github.voicegate.paper;

import org.junit.jupiter.api.Test;

import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SendQueueTest {
    /** A socket whose sends finish only when the test says so, failing like the JDK's if two overlap. */
    private static final class SlowSocket implements WebSocket {
        final List<Object> sent = new ArrayList<>();
        CompletableFuture<WebSocket> pending;

        private CompletableFuture<WebSocket> send(Object frame) {
            if (pending != null && !pending.isDone()) throw new IllegalStateException("send pending");
            sent.add(frame);
            pending = new CompletableFuture<>();
            return pending;
        }

        void finish() {
            pending.complete(this);
        }

        @Override public CompletableFuture<WebSocket> sendText(CharSequence data, boolean last) {
            return send(data.toString());
        }

        @Override public CompletableFuture<WebSocket> sendBinary(ByteBuffer data, boolean last) {
            return send(data.get(0));
        }

        @Override public CompletableFuture<WebSocket> sendPing(ByteBuffer message) {
            throw new UnsupportedOperationException();
        }

        @Override public CompletableFuture<WebSocket> sendPong(ByteBuffer message) {
            throw new UnsupportedOperationException();
        }

        @Override public CompletableFuture<WebSocket> sendClose(int statusCode, String reason) {
            throw new UnsupportedOperationException();
        }

        @Override public void request(long n) { }

        @Override public String getSubprotocol() {
            return "";
        }

        @Override public boolean isOutputClosed() {
            return false;
        }

        @Override public boolean isInputClosed() {
            return false;
        }

        @Override public void abort() { }
    }

    private final SlowSocket ws = new SlowSocket();
    private final List<Throwable> failures = new ArrayList<>();
    // Room for 3, the last one kept for control.
    private final SendQueue queue = new SendQueue(ws, 3, 1, Runnable::run, failures::add);

    @Test
    void sendsInOrderOneAtATime() {
        queue.text("a");
        queue.audio(new byte[] {1});
        queue.text("b");
        assertEquals(List.of("a"), ws.sent);
        ws.finish();
        ws.finish();
        ws.finish();
        assertEquals(List.of("a", (byte) 1, "b"), ws.sent);
        assertTrue(failures.isEmpty());
    }

    @Test
    void dropsAudioWhenFull() {
        queue.text("in flight");
        queue.text("a");
        queue.text("b");
        queue.text("c");
        queue.audio(new byte[] {1});
        assertTrue(failures.isEmpty());
        ws.finish();
        ws.finish();
        ws.finish();
        ws.finish();
        assertEquals(List.of("in flight", "a", "b", "c"), ws.sent);
    }

    @Test
    void audioAndPosesLeaveTheReserveForControl() {
        queue.text("in flight");
        queue.audio(new byte[] {1});
        queue.droppable("pose 1");
        queue.audio(new byte[] {2});
        queue.droppable("pose 2");
        queue.text("roster");
        assertTrue(failures.isEmpty(), "a stall in audio must not fail the connection");
        ws.finish();
        ws.finish();
        ws.finish();
        ws.finish();
        assertEquals(List.of("in flight", (byte) 1, "pose 1", "roster"), ws.sent);
    }

    @Test
    void controlThatDoesNotFitFailsTheConnection() {
        queue.text("in flight");
        queue.text("a");
        queue.text("b");
        queue.text("c");
        queue.text("roster");
        assertEquals(1, failures.size());
        ws.finish();
        assertEquals(List.of("in flight"), ws.sent);
        queue.text("after");
        assertFalse(ws.sent.contains("after"));
    }

    @Test
    void sendsRunOnTheExecutor() {
        List<Runnable> tasks = new ArrayList<>();
        SendQueue onExecutor = new SendQueue(ws, 3, 1, tasks::add, failures::add);
        onExecutor.text("a");
        assertEquals(List.of(), ws.sent, "nothing is sent on the caller's thread");
        tasks.removeFirst().run();
        assertEquals(List.of("a"), ws.sent);
        onExecutor.text("b");
        ws.finish();
        assertEquals(List.of("a"), ws.sent, "the next send waits for the executor too");
        tasks.removeFirst().run();
        assertEquals(List.of("a", "b"), ws.sent);
    }

    @Test
    void failedSendFailsTheConnection() {
        queue.text("a");
        queue.text("b");
        ws.pending.completeExceptionally(new RuntimeException("socket closed"));
        assertEquals(1, failures.size());
        assertEquals(List.of("a"), ws.sent);
    }
}
