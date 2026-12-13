package me.aleksilassila.litematica.printer.integration.inventory;

import me.aleksilassila.litematica.printer.PrinterDebug;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeComponent;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.utils.PrintReservePolicy;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Serializes external material acquisition through one tokenized provider chain.
 *
 * <p>Repeated requests for the same item poll the active token. Requests for another item wait
 * behind it, preventing pick-block, printing and third-party integrations from retrieving the
 * same stack twice.</p>
 */
public final class MaterialRequestCoordinator implements RuntimeComponent {
    private final List<InventoryProvider> providers;
    private final List<InventoryProvider> carriedBoxProviders;
    private final List<InventoryProvider> quickShulkerProviders;
    private long nextToken = 1L;
    private long deliveredPickToken;
    private long tick;
    private ActiveRequest active;

    public MaterialRequestCoordinator(List<InventoryProvider> providers) {
        if (providers == null || providers.isEmpty()) {
            throw new IllegalArgumentException("providers must not be empty");
        }
        this.providers = List.copyOf(providers);
        this.carriedBoxProviders = this.providers.stream().filter(InventoryProvider::supportsCarriedBoxFallback).toList();
        this.quickShulkerProviders = this.carriedBoxProviders.stream()
                .filter(provider -> provider.id().equals("quick_shulker")).toList();
    }

    public MaterialReservation request(Item item, MaterialRequest.Source source) {
        return this.request(item, 1, source);
    }

    public MaterialReservation request(Item item, int minimumCount, MaterialRequest.Source source) {
        if (item == null) {
            throw new IllegalArgumentException("item must not be null");
        }
        return this.request(List.of(item), item, minimumCount, source, false);
    }

    public MaterialReservation request(Item[] acceptedItems, MaterialRequest.Source source) {
        if (acceptedItems == null || acceptedItems.length == 0) {
            throw new IllegalArgumentException("acceptedItems must not be empty");
        }
        return this.request(Arrays.asList(acceptedItems), acceptedItems[0], source);
    }

    public MaterialReservation request(
            List<Item> acceptedItems,
            Item preferredItem,
            MaterialRequest.Source source
    ) {
        return request(acceptedItems, preferredItem, 1, source, false);
    }

    public MaterialReservation requestEmptyShulker(Item item) {
        return request(List.of(item), item, 1, MaterialRequest.Source.PRINT, true);
    }

    public MaterialReservation requestMissingPrint(List<Item> items, boolean emptyShulkerOnly, LocalPlayer reservePlayer) {
        var request = new MaterialRequest(this.nextToken, items, items.getFirst(), 1, MaterialRequest.Source.PRINT, emptyShulkerOnly);
        return request(request, this.providers, true, reservePlayer);
    }

    public MaterialReservation requestMissingPick(ItemStack stack) {
        return request(MaterialRequest.pick(this.nextToken, stack), this.providers, true);
    }

    public MaterialReservation requestMissingPick(Item item) {
        return request(MaterialRequest.single(this.nextToken, item, 1, MaterialRequest.Source.PICK_BLOCK), this.providers, true);
    }

    /** An authoritative EMPTY permits local supply, including a known stack in a carried box. */
    public MaterialReservation requestFromCarriedBox(Item item) {
        return requestFromCarriedBox(item, null);
    }

    public MaterialReservation requestFromCarriedBox(Item item, LocalPlayer reservePlayer) {
        var request = MaterialRequest.single(this.nextToken, item, 1, MaterialRequest.Source.PRINT);
        return request(request, this.carriedBoxProviders, false, reservePlayer);
    }

    public MaterialReservation requestTrenchVariant(ItemStack stack) {
        Item item = stack.getItem();
        var request = new MaterialRequest(this.nextToken, List.of(item), item, 1, MaterialRequest.Source.MINE,
                false, stack.getComponentsPatch());
        return request(request, this.quickShulkerProviders, false);
    }

    private MaterialReservation request(List<Item> acceptedItems, Item preferredItem, int minimumCount,
                                        MaterialRequest.Source source, boolean emptyShulkerOnly) {
        return request(new MaterialRequest(this.nextToken, acceptedItems, preferredItem, minimumCount,
                source, emptyShulkerOnly), this.providers, false);
    }

    private MaterialReservation request(MaterialRequest requested, List<InventoryProvider> providers, boolean inventoryChecked) {
        return request(requested, providers, inventoryChecked, null);
    }

    private MaterialReservation request(MaterialRequest requested, List<InventoryProvider> providers, boolean inventoryChecked,
                                        LocalPlayer reservePlayer) {
        // Only a fresh, synchronous dispatch may reuse the caller's inventory lookup.
        inventoryChecked &= this.active == null;
        if (this.active != null && (this.active.providers != providers || !sameRequirement(this.active.request, requested, reservePlayer != null))) {
            MaterialReservation current = this.advance(false);
            if (current.state() == MaterialReservation.State.PENDING) {
                return current;
            }
        }
        if (this.active == null) {
            for (var provider : this.providers) {
                var delivery = provider.unsettledDelivery();
                if (delivery != null && provider.supports(requested)
                        && requested.acceptedItems().stream().anyMatch(delivery::accepts)) {
                    return new MaterialReservation(delivery.token(), MaterialReservation.State.PENDING);
                }
            }
            if (reservePlayer != null) requested = requested.forReservedPrint(reservePlayer);
            this.nextToken++;
            this.active = new ActiveRequest(requested, providers, 0, false, this.tick);
        }
        return this.advance(inventoryChecked);
    }

    public void tick() {
        this.tick++;
        for (var provider : this.providers) provider.unsettledDelivery();
        if (this.active != null) {
            this.advance(false);
        }
    }

    public boolean isBusy() {
        return this.active != null;
    }

    public long activeToken() {
        return this.active == null ? 0L : this.active.request.token();
    }

    public boolean guardUnopenedPrint(Item[] items, java.util.function.BooleanSupplier stillReachable) {
        if (this.active == null || this.active.request.source() != MaterialRequest.Source.PRINT
                || !this.active.request.acceptedItems().equals(Arrays.asList(items))) return false;
        return this.active.providers.get(this.active.providerIndex).guardUnopenedPrint(this.active.request, stillReachable);
    }

    public long activePickToken(ItemStack stack) {
        return this.active != null && this.active.request.source() == MaterialRequest.Source.PICK_BLOCK
                && this.active.request.acceptsStack(stack)
                && (this.active.request.requiredComponents() != null || stack.getComponentsPatch().isEmpty())
                ? this.active.request.token() : 0L;
    }

    public boolean wasPickDelivered(long token) {
        return token != 0 && this.deliveredPickToken == token;
    }

    public Item activeItem() {
        return this.active == null ? null : this.active.request.preferredItem();
    }

    public List<Item> activeItems() {
        return this.active == null ? List.of() : this.active.request.acceptedItems();
    }

    public boolean blocksPrinterWhilePending() {
        if (this.active == null || this.active.providerIndex >= this.active.providers.size()) {
            return false;
        }
        return this.active.providers.get(this.active.providerIndex).blocksPrinterWhilePending();
    }

    @Override
    public void onEpochChanged(RuntimeEvent.EpochChanged event) {
        if ("work_switch_off".equals(event.reason())) {
            for (var provider : this.providers) provider.cancelWork();
            this.clearRequests();
        } else {
            this.reset();
        }
    }

    /** Cancel production only; providers retain their existing in-flight recovery leases. */
    public void cancelOwner(String owner) {
        if (this.active == null || !this.active.request.source().name().equalsIgnoreCase(owner)) return;
        if (this.active.started) this.active.providers.get(this.active.providerIndex).cancelWork();
        this.active = null;
    }

    public void reset() {
        for (InventoryProvider provider : this.providers) {
            provider.reset();
        }
        this.clearRequests();
    }

    private void clearRequests() {
        this.active = null;
        this.deliveredPickToken = 0;
        this.tick = 0L;
    }

    private MaterialReservation advance(boolean inventoryChecked) {
        while (this.active != null && this.active.providerIndex < this.active.providers.size()) {
            InventoryProvider provider = this.active.providers.get(this.active.providerIndex);
            if (!provider.supports(this.active.request)) {
                this.active = this.active.nextProvider(this.tick);
                continue;
            }
            MaterialReservation result;
            if (this.active.started) {
                result = provider.status(this.active.request);
            } else {
                result = provider.request(this.active.request, inventoryChecked);
                if (PrinterDebug.ENABLED && result.state() != MaterialReservation.State.UNAVAILABLE && PrinterDebug.MATERIAL_REQUEST.sample()) PrinterDebug.log("material request token={} source={} item={} provider={} result={}",
                        this.active.request.token(), this.active.request.source(), this.active.request.preferredItem(), provider.id(), result.state());
                this.active = this.active.startedAt(this.tick);
            }

            if (result.state() == MaterialReservation.State.AVAILABLE || result.state() == MaterialReservation.State.CANCELLED) {
                if (PrinterDebug.MATERIAL_RESULT.sample()) PrinterDebug.log("material finished token={} source={} item={} provider={} result={}",
                        this.active.request.token(), this.active.request.source(), this.active.request.preferredItem(), provider.id(), result.state());
                if (result.state() == MaterialReservation.State.AVAILABLE && this.active.request.source() == MaterialRequest.Source.PICK_BLOCK) {
                    this.deliveredPickToken = this.active.request.token();
                }
                this.active = null;
                return result;
            }
            if (result.state() == MaterialReservation.State.PENDING && provider.isWaitingToStart()) {
                this.active = this.active.waitingToStart();
                return result;
            }
            if (this.active.providerStartedTick < 0L) {
                this.active = this.active.startedAt(this.tick);
            }
            long timeoutTicks = Math.max(1L, provider.pendingTimeoutTicks());
            if (result.state() == MaterialReservation.State.PENDING
                    && this.tick - this.active.providerStartedTick <= timeoutTicks) {
                return result;
            }
            if (result.state() == MaterialReservation.State.PENDING) {
                // A timed-out provider may still own inventory/main-hand leases. Release its
                // operation before advancing, otherwise an unavailable material can permanently
                // block printing even though the coordinator itself is no longer busy.
                if (PrinterDebug.MATERIAL_TIMEOUT.sample()) PrinterDebug.log("material timeout token={} source={} item={} provider={} waitedTicks={}",
                        this.active.request.token(), this.active.request.source(), this.active.request.preferredItem(), provider.id(),
                        this.tick - this.active.providerStartedTick);
                provider.reset();
            } else if (PrinterDebug.MATERIAL_FALLBACK.sample()) {
                PrinterDebug.log("material provider unavailable token={} item={} provider={}", this.active.request.token(),
                        this.active.request.preferredItem(), provider.id());
            }
            this.active = this.active.nextProvider(this.tick);
        }

        long token = this.active == null ? 0L : this.active.request.token();
        if (this.active != null && PrinterDebug.MATERIAL_MISSING.sample()) PrinterDebug.log("material unavailable token={} source={} item={}",
                token, this.active.request.source(), this.active.request.preferredItem());
        this.active = null;
        return new MaterialReservation(token, MaterialReservation.State.UNAVAILABLE);
    }

    private static boolean sameRequirement(MaterialRequest left, MaterialRequest right, boolean reservedPrint) {
        return left.source() == right.source()
                && left.emptyShulkerOnly() == right.emptyShulkerOnly()
                && left.isReservedPrint() == reservedPrint && (reservedPrint || left.minimumCount() == right.minimumCount())
                && (!reservedPrint || left.stackReserve() == PrintReservePolicy.activeStackReserve())
                && Objects.equals(left.requiredComponents(), right.requiredComponents())
                && left.preferredItem() == right.preferredItem()
                && left.acceptedItems().equals(right.acceptedItems());
    }

    private record ActiveRequest(
            MaterialRequest request,
            List<InventoryProvider> providers,
            int providerIndex,
            boolean started,
            long providerStartedTick
    ) {
        ActiveRequest startedAt(long tick) {
            return new ActiveRequest(this.request, this.providers, this.providerIndex, true, tick);
        }

        ActiveRequest waitingToStart() {
            return new ActiveRequest(this.request, this.providers, this.providerIndex, true, -1L);
        }

        ActiveRequest nextProvider(long tick) {
            return new ActiveRequest(this.request, this.providers, this.providerIndex + 1, false, tick);
        }
    }
}
