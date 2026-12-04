package me.aleksilassila.litematica.printer.integration.quickshulker;

/** Pure lifecycle state for one orderly-storage restore transaction. */
final class RestoreSession<T> {
    private T pending;
    private long spaceRequestToken;
    private boolean waitingForContainer;
    private int timeoutTicks;
    private boolean pressureRecoveryActive;
    private long nextRestoreTick = Long.MIN_VALUE;
    private long lastActivityTick = Long.MIN_VALUE;

    void reset() {
        this.clearPending();
        this.pressureRecoveryActive = false;
        this.nextRestoreTick = Long.MIN_VALUE;
        this.lastActivityTick = Long.MIN_VALUE;
    }

    boolean schedule(T value) {
        return schedule(value, 0L);
    }

    boolean schedule(T value, long spaceRequestToken) {
        if (value == null || this.pending != null) {
            return false;
        }
        this.pending = value;
        this.spaceRequestToken = spaceRequestToken;
        return true;
    }

    T pending() {
        return this.pending;
    }

    long spaceRequestToken() { return this.spaceRequestToken; }

    boolean hasPending() {
        return this.pending != null;
    }

    boolean isWaitingForContainer() {
        return this.waitingForContainer && this.pending != null;
    }

    void beginContainerWait(int timeoutTicks) {
        if (this.pending == null) {
            return;
        }
        this.waitingForContainer = true;
        this.timeoutTicks = Math.max(0, timeoutTicks);
    }

    void stopContainerWait() {
        this.waitingForContainer = false;
        this.timeoutTicks = 0;
    }

    boolean tickContainerTimeout() {
        if (!this.waitingForContainer || this.timeoutTicks <= 0) {
            return false;
        }
        this.timeoutTicks--;
        return this.timeoutTicks == 0;
    }

    T clearPending() {
        T previous = this.pending;
        this.pending = null;
        this.spaceRequestToken = 0L;
        this.stopContainerWait();
        return previous;
    }

    boolean resumePending(Runnable openContainer) {
        if (!this.hasPending()) return false;
        if (!this.isWaitingForContainer()) openContainer.run();
        return true;
    }

    boolean deferUnopenedRestore(long currentTick, boolean draining) {
        this.markActivity(currentTick);
        // A sent open or return click still owns its menu/cursor until it safely settles.
        if (draining || this.isWaitingForContainer()) return false;
        this.clearPending();
        return true;
    }

    void yieldToWork(long currentTick) {
        // Leave the next normal work tick free before selecting another maintenance transaction.
        // Already-pending returns and in-flight cursor recovery continue without this delay.
        if (this.nextRestoreTick == Long.MIN_VALUE) this.nextRestoreTick = currentTick + 2L;
    }

    boolean shouldYieldNewRestore(long currentTick) {
        if (currentTick < this.nextRestoreTick) return true;
        // Only a maintenance pass can rearm the yield; repeated deliveries cannot extend it.
        this.nextRestoreTick = Long.MIN_VALUE;
        return false;
    }

    void markActivity(long currentTick) {
        this.lastActivityTick = currentTick;
    }

    void clearActivity() {
        this.lastActivityTick = Long.MIN_VALUE;
    }

    void normalizeActivity(long currentTick) {
        if (this.lastActivityTick == Long.MIN_VALUE || currentTick < this.lastActivityTick) {
            this.lastActivityTick = currentTick;
        }
    }

    long lastActivityTick() {
        return this.lastActivityTick;
    }

    void updatePressureRecovery(int freeSlots, int triggerFreeSlots, int targetFreeSlots) {
        if (freeSlots <= triggerFreeSlots) {
            this.pressureRecoveryActive = true;
        } else if (freeSlots >= targetFreeSlots) {
            this.pressureRecoveryActive = false;
        }
    }

    boolean isPressureRecoveryActive() {
        return this.pressureRecoveryActive;
    }

    void clearPressureRecovery() {
        this.pressureRecoveryActive = false;
    }
}
