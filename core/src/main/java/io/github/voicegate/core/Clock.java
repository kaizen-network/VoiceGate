package io.github.voicegate.core;

/** Epoch milliseconds, injectable so tests can move time. */
@FunctionalInterface
public interface Clock {
    Clock SYSTEM = System::currentTimeMillis;

    long nowMillis();
}
