package me.aleksilassila.litematica.printer.integration.inventory;

import org.jetbrains.annotations.Nullable;

/** Capability boundary implemented by inventory integrations. */
public interface InventoryProvider {
    String id();

    /** May observe an existing delivery or withdraw from a carried box, without starting a remote request. */
    default boolean supportsCarriedBoxFallback() { return false; }

    default boolean supports(MaterialRequest request) {
        return !request.hasCustomComponents();
    }

    MaterialReservation request(MaterialRequest request);

    /** An initial pick may already have checked the player's loose stacks in this call. */
    default MaterialReservation request(MaterialRequest request, boolean inventoryChecked) { return request(request); }

    /** Polls a request previously accepted by this provider without issuing it again. */
    default MaterialReservation status(MaterialRequest request) {
        return new MaterialReservation(request.token(), MaterialReservation.State.UNAVAILABLE);
    }

    /** Maximum number of client ticks a pending request may stay with this provider. */
    default long pendingTimeoutTicks() {
        return 80L;
    }

    /** External work must finish before this provider can send the current request. */
    default boolean isWaitingToStart() {
        return false;
    }

    /** A cancelled request whose server delivery may still arrive. Holds no inventory resources. */
    default @Nullable MaterialRequest unsettledDelivery() { return null; }

    /** Binds a print target before sending. True when this first binding may continue printing while queued. */
    default boolean guardUnopenedPrint(MaterialRequest request, java.util.function.BooleanSupplier stillReachable) { return false; }

    /** Whether a pending request must pause the whole printer while it owns resources. */
    default boolean blocksPrinterWhilePending() {
        return true;
    }

    default void tick() {
    }

    /** Cancel production within the same session. An issued server request may still deliver. */
    default void cancelWork() { reset(); }

    default void reset() {
    }
}
