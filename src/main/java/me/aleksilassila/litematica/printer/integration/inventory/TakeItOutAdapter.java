package me.aleksilassila.litematica.printer.integration.inventory;

import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.mods.TakeItOutUtils;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.printer.action.ActionPort;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import java.util.EnumSet;

/** Reflection-backed Take It Out capability isolated from feature code. */
public final class TakeItOutAdapter implements InventoryProvider {
    private static final String LEASE_OWNER = "take_it_out";
    private final ActionPort actionBroker;
    private final TakeItOutPort takeItOut;
    private boolean resourcesAcquired;
    private long activeToken;
    private Item requestedItem;
    private int acquireRetries;
    private boolean waitingForExternal;
    private ItemStack ownedPending = ItemStack.EMPTY;
    private Object requestConnection;
    private Object requestLevel;

    public TakeItOutAdapter(ActionPort actionBroker) {
        this(actionBroker, new TakeItOutPort() {
            @Override public boolean autoTakeoutEnabled() { return TakeItOutUtils.isAutoTakeoutEnabled(); }
            @Override public ItemStack awaitingStack() { return TakeItOutUtils.getAwaitingStack(); }
            @Override public boolean tryRequestItem(Item item, MaterialRequest request) {
                return TakeItOutUtils.tryRequestItem(item, request);
            }
            @Override public void resetPending() { TakeItOutUtils.resetPending(); }
        });
    }

    public TakeItOutAdapter(ActionPort actionBroker, TakeItOutPort takeItOut) {
        this.actionBroker = actionBroker;
        this.takeItOut = takeItOut;
    }

    @Override
    public String id() {
        return "take_it_out";
    }

    @Override
    public boolean supports(MaterialRequest request) {
        // TIO's carried-box packet identifies slots only; its server receives no expected stack to verify.
        return !request.hasCustomComponents();
    }

    @Override
    public MaterialReservation request(MaterialRequest request) {
        return request(request, false);
    }

    @Override
    public MaterialReservation request(MaterialRequest request, boolean inventoryChecked) {
        boolean externalTransfer = !this.takeItOut.awaitingStack().isEmpty();
        if (!externalTransfer && !this.takeItOut.autoTakeoutEnabled()) {
            this.releaseResources();
            return unavailable(request);
        }
        var player = Minecraft.getInstance().player;
        if (!externalTransfer && request.source() == MaterialRequest.Source.PICK_BLOCK
                && player != null && player.containerMenu != player.inventoryMenu) {
            this.releaseResources();
            this.waitingForExternal = true;
            return pending(request);
        }
        if (!this.acquireResources()) {
            return pending(request);
        }
        if (externalTransfer) {
            this.waitingForExternal = true;
            return pending(request);
        }
        this.waitingForExternal = false;
        Item availableItem = inventoryChecked ? null : request.findAvailableItem(Minecraft.getInstance().player);
        if (availableItem != null) {
            selectCompletedPickBlockItem(request, availableItem);
            this.releaseResources();
            return MaterialReservation.available(request, availableItem);
        }
        for (Item item : request.acceptedItems()) {
            if (this.takeItOut.tryRequestItem(item, request)) {
                this.activeToken = request.token();
                this.requestedItem = item;
                this.ownedPending = this.takeItOut.awaitingStack();
                this.requestConnection = Minecraft.getInstance().getConnection();
                this.requestLevel = Minecraft.getInstance().level;
                return pending(request);
            }
        }
        this.releaseResources();
        return unavailable(request);
    }

    @Override
    public MaterialReservation status(MaterialRequest request) {
        if (this.waitingForExternal) {
            if (!this.takeItOut.awaitingStack().isEmpty()) {
                return pending(request);
            }
            this.waitingForExternal = false;
            return this.request(request);
        }
        Item availableItem = request.findAvailableItem(Minecraft.getInstance().player);
        if (availableItem != null) {
            selectCompletedPickBlockItem(request, availableItem);
            this.releaseResources();
            return MaterialReservation.available(request, availableItem);
        }
        if (!this.resourcesAcquired) {
            if (this.acquireRetries++ >= 10) {
                this.acquireRetries = 0;
                this.releaseResources();
                return unavailable(request);
            }
            return this.request(request);
        }
        if (this.activeToken == request.token()
                && this.requestedItem != null
                // Take It Out clears awaitingStack for any same-type local stack, including a
                // filled box or an insufficient partial stack. Keep the existing response
                // deadline until the stricter requirement is actually satisfied.
                && (request.requiredComponents() != null || request.emptyShulkerOnly() || request.minimumCount() > 1 || request.isReservedPrint()
                    || this.takeItOut.isAwaitingItem(this.requestedItem))) {
            return pending(request);
        }
        this.releaseResources();
        return unavailable(request);
    }

    @Override
    public boolean isWaitingToStart() {
        return this.waitingForExternal;
    }

    @Override
    public boolean ownsPickDelivery(long token) {
        return this.activeToken == token;
    }

    @Override
    public void reset() {
        Minecraft client = Minecraft.getInstance();
        if (!this.ownedPending.isEmpty()
                && this.takeItOut.awaitingStack() == this.ownedPending
                && client.getConnection() == this.requestConnection
                && client.level == this.requestLevel) {
            this.takeItOut.resetPending();
        }
        this.releaseResources();
    }

    private static MaterialReservation pending(MaterialRequest request) {
        return new MaterialReservation(request.token(), MaterialReservation.State.PENDING);
    }

    private static MaterialReservation unavailable(MaterialRequest request) {
        return new MaterialReservation(request.token(), MaterialReservation.State.UNAVAILABLE);
    }

    private boolean acquireResources() {
        if (this.resourcesAcquired) {
            return true;
        }
        this.resourcesAcquired = this.actionBroker.tryAcquire(
                LEASE_OWNER,
                EnumSet.of(ResourceLease.MAIN_HAND, ResourceLease.INVENTORY, ResourceLease.CONTAINER),
                0L
        );
        return this.resourcesAcquired;
    }

    private void releaseResources() {
        if (this.resourcesAcquired) {
            this.actionBroker.releaseOwner(LEASE_OWNER);
        }
        this.resourcesAcquired = false;
        this.activeToken = 0L;
        this.requestedItem = null;
        this.acquireRetries = 0;
        this.waitingForExternal = false;
        this.ownedPending = ItemStack.EMPTY;
        this.requestConnection = null;
        this.requestLevel = null;
    }

    private static void selectCompletedPickBlockItem(MaterialRequest request, Item item) {
        Minecraft client = Minecraft.getInstance();
        if ((request.source() == MaterialRequest.Source.PICK_BLOCK
                || request.source() == MaterialRequest.Source.TAKE_IT_OUT_PICK)
                && client.player != null
                && client.player.containerMenu == client.player.inventoryMenu) {
            InventoryUtils.setPickedItemToHand(new ItemStack(item), client);
        }
    }
}
