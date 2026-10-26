package io.github.voicegate.relay;

/** What the hub knows about one player. Mutated only by {@link Hub}. */
final class Player {
    String name;
    /** ready or mod while on a backend; null while offline. */
    String state;
    BackendLink backend;
    /** True only while ready on {@link #backend} and enable was sent there, so mic audio may flow. */
    boolean enabled;
}
