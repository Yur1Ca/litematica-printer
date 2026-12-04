package me.aleksilassila.litematica.printer.integration.inventory;

import java.util.function.Supplier;
import me.aleksilassila.litematica.printer.utils.mods.TakeItOutUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;

/** Lets a native TIO delivery finish before another provider requests the same material. */
public final class TakeItOutAdapter implements InventoryProvider {
    private final Supplier<ItemStack> awaitingStack;

    public TakeItOutAdapter() { this(TakeItOutUtils::getAwaitingStack); }

    public TakeItOutAdapter(Supplier<ItemStack> awaitingStack) { this.awaitingStack = awaitingStack; }

    @Override public String id() { return "take_it_out"; }
    @Override public boolean supportsCarriedBoxFallback() { return true; }


    @Override public boolean supports(MaterialRequest request) {
        return request.source() != MaterialRequest.Source.PICK_BLOCK && !request.hasCustomComponents();
    }

    @Override public MaterialReservation request(MaterialRequest request) {
        return new MaterialReservation(request.token(), isAwaiting(request)
                ? MaterialReservation.State.PENDING : MaterialReservation.State.UNAVAILABLE);
    }

    @Override public MaterialReservation status(MaterialRequest request) {
        var availableItem = request.findAvailableItem(Minecraft.getInstance().player);
        return availableItem == null ? request(request) : MaterialReservation.available(request, availableItem);
    }

    @Override public boolean blocksPrinterWhilePending() { return false; }

    private boolean isAwaiting(MaterialRequest request) {
        var stack = awaitingStack.get();
        return !stack.isEmpty() && request.accepts(stack.getItem());
    }
}
