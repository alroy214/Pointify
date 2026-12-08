package com.alroy.pointify.enabler;

/** Publication generation and bounded validity. Caller serializes access. Zero is never a valid token. */
final class BridgeLease {
    static final long LEASE_MS = 90_000;
    private long generation;
    private long deadline;
    private boolean published;

    void renew(long now) {
        if (!published || now >= deadline) generation++;
        published = true;
        deadline = now + LEASE_MS;
    }

    boolean lose() {
        boolean wasPublished = published;
        published = false;
        return wasPublished;
    }

    boolean hasPublication() { return published; }

    long deadline() { return deadline; }

    long token(long now) {
        return published && now < deadline ? generation : 0;
    }
}
