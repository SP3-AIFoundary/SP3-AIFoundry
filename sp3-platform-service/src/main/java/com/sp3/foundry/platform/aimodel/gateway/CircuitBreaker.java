package com.sp3.foundry.platform.aimodel.gateway;

import java.time.Clock;
import java.time.Instant;

/**
 * Minimal circuit breaker over the last {@value #WINDOW} outcomes. It opens when at least {@value #MIN_CALLS} outcomes
 * are recorded and the failure rate reaches the threshold, stays open for the configured time, then lets one trial
 * call through (half-open): success closes it, failure re-opens it. Thresholds are passed per call so that a changed
 * provider setting applies without a restart.
 */
final class CircuitBreaker {

    static final int WINDOW = 20;
    static final int MIN_CALLS = 10;

    enum State { CLOSED, OPEN, HALF_OPEN }

    private final Clock clock;
    private final boolean[] failures = new boolean[WINDOW];
    private int recorded;
    private int next;
    private State state = State.CLOSED;
    private Instant openedAt;
    private boolean trialInFlight;

    CircuitBreaker(Clock clock) {
        this.clock = clock;
    }

    synchronized boolean tryAcquire(int openSeconds) {
        if (state == State.OPEN) {
            if (clock.instant().isBefore(openedAt.plusSeconds(openSeconds))) {
                return false;
            }
            state = State.HALF_OPEN;
            trialInFlight = false;
        }
        if (state == State.HALF_OPEN) {
            if (trialInFlight) {
                return false;
            }
            trialInFlight = true;
        }
        return true;
    }

    synchronized void recordSuccess() {
        if (state == State.HALF_OPEN) {
            reset();
            return;
        }
        push(false);
    }

    synchronized void recordFailure(int failureRatePercent) {
        if (state == State.HALF_OPEN) {
            open();
            return;
        }
        push(true);
        if (recorded >= MIN_CALLS && failureCount() * 100 >= failureRatePercent * recorded) {
            open();
        }
    }

    /** An attempt that ended in an error that says nothing about provider health releases a trial slot. */
    synchronized void recordNeutral() {
        if (state == State.HALF_OPEN) {
            trialInFlight = false;
        }
    }

    synchronized State state() { return state; }

    private void open() {
        state = State.OPEN;
        openedAt = clock.instant();
        trialInFlight = false;
    }

    private void reset() {
        state = State.CLOSED;
        recorded = 0;
        next = 0;
        trialInFlight = false;
    }

    private void push(boolean failed) {
        failures[next] = failed;
        next = (next + 1) % WINDOW;
        if (recorded < WINDOW) {
            recorded++;
        }
    }

    private int failureCount() {
        int count = 0;
        for (int i = 0; i < recorded; i++) {
            if (failures[i]) {
                count++;
            }
        }
        return count;
    }
}
