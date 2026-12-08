package com.alroy.pointify.enabler;

/** Monotonic elapsed-realtime deadline shared by the two processes. */
final class CommandDeadline {
    static final long MAX_MS = 5000;
    private CommandDeadline() {}
    static boolean valid(long now, long deadline) {
        return now >= 0 && deadline > now && deadline - now <= MAX_MS;
    }
}
