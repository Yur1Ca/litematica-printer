package me.aleksilassila.litematica.printer.integration.inventory;

/** Capability boundary implemented by inventory integrations. */
public interface InventoryProvider {
    String id();

    /** Can withdraw from carried boxes without requesting items from remote storage. */
    default boolean isCarriedBoxProvider() { return false; }

    /** A third-party automatic pick may use only its own transport, never other sources. */
    default boolean supports(MaterialRequest request) {
        return request.source() != MaterialRequest.Source.TAKE_IT_OUT_PICK && !request.hasCustomComponents();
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

    /** An accepted external pick may still deliver after its local wait marker expires. */
    default boolean ownsPickDelivery(long token) { return false; }

    /** Binds the ordinary print target only while this provider is waiting to send its first request. */
    default void guardUnopenedPrint(MaterialRequest request, java.util.function.BooleanSupplier stillReachable) { }

    /** Whether a pending request must pause the whole printer while it owns resources. */
    default boolean blocksPrinterWhilePending() {
        return true;
    }

    default void tick() {
    }

    default void reset() {
    }
}
