package com.hoyin1600p.cma.control;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/** Thread-safe instance ownership. Expiration never makes cleanup look complete. */
public final class ControlOwnership {
    public enum State { IDLE, ACTIVE, RELEASING }
    private final LongSupplier clock;
    private final String bootId = UUID.randomUUID().toString();
    private State state = State.IDLE;
    private String owner = "", token = "", claimId = "", reason = "";
    private long deadline;
    private long generation;
    public ControlOwnership() { this(System::nanoTime); }
    ControlOwnership(LongSupplier clock) { this.clock = clock; }

    public synchronized Map<String, Object> claim(String owner, String requestId) {
        expire();
        UUID.fromString(owner); UUID.fromString(requestId);
        if (state == State.ACTIVE && this.owner.equals(owner) && claimId.equals(requestId)) return receipt();
        if (state != State.IDLE) throw new IllegalStateException("Another controller owns this instance or cleanup is pending");
        this.owner = owner; claimId = requestId; token = UUID.randomUUID().toString();
        state = State.ACTIVE; reason = ""; generation++; renewDeadline();
        return receipt();
    }
    public synchronized Map<String, Object> renew(String token) {
        requireToken(token); renewDeadline(); return snapshot();
    }
    public synchronized void release(String token, String reason) {
        expire();
        if (state == State.IDLE || token == null || !this.token.equals(token)) throw new IllegalStateException("Stale control lease");
        revoke(reason);
    }
    public synchronized void revoke(String reason) {
        if (state != State.IDLE) { state = State.RELEASING; this.reason = reason; }
    }
    public synchronized void cleanupComplete() {
        if (state == State.RELEASING) { state = State.IDLE; token = ""; owner = ""; claimId = ""; }
    }
    public synchronized boolean active() { expire(); return state == State.ACTIVE; }
    public synchronized boolean occupied() { expire(); return state != State.IDLE; }
    public synchronized boolean releasing() { expire(); return state == State.RELEASING; }
    public synchronized long generation() { return generation; }
    public synchronized boolean valid(String token) {
        expire(); return state == State.ACTIVE && token != null && !token.isEmpty() && this.token.equals(token);
    }
    public synchronized void require(String token, boolean readOnly) {
        expire();
        if (readOnly) return;
        if (state == State.IDLE && (token == null || token.isEmpty())) return;
        requireToken(token);
    }
    private void requireToken(String token) {
        if (!valid(token)) throw new IllegalStateException("Exclusive controller lease is missing, expired or revoked");
    }
    private void renewDeadline() { deadline = clock.getAsLong() + 10_000_000_000L; }
    private void expire() {
        if (state == State.ACTIVE && clock.getAsLong() - deadline >= 0) revoke("lease_expired");
    }
    public synchronized Map<String, Object> snapshot() {
        expire();
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("bootId", bootId); value.put("state", state.name()); value.put("ownerId", owner);
        value.put("generation", generation); value.put("reason", reason);
        value.put("leaseMillisRemaining", state == State.ACTIVE ? Math.max(0, (deadline-clock.getAsLong())/1_000_000L) : 0L);
        value.put("cleanupComplete", state == State.IDLE);
        return value;
    }
    private Map<String, Object> receipt() {
        Map<String, Object> value = snapshot(); value.put("leaseToken", token); return value;
    }
}
