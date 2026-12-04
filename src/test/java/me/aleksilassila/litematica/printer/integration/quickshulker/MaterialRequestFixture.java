//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEpoch;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeEvent;
import me.aleksilassila.litematica.printer.core.runtime.RuntimeScope;
import me.aleksilassila.litematica.printer.integration.inventory.*;
import me.aleksilassila.litematica.printer.printer.ActionManager;
import me.aleksilassila.litematica.printer.printer.action.ActionBroker;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import static me.aleksilassila.litematica.printer.integration.quickshulker.CancelledSwapLifecycleTest.set;
import static me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerPacketContractTest.allocate;

class MaterialRequestFixture {

    /** Simulates an owned asynchronous provider without requiring an external mod. */
    static final class ExternalProvider implements InventoryProvider {
        boolean enabled = true;
        final List<Item> sent = new ArrayList<>();
        private final ActionBroker broker;

        ExternalProvider(ActionBroker broker) {
            this.broker = broker;
        }

        @Override public String id() { return "test_external"; }

        @Override public MaterialReservation request(MaterialRequest request) {
            var state = MaterialReservation.State.UNAVAILABLE;
            if (enabled && broker.tryAcquire(id(),
                    EnumSet.of(ResourceLease.INVENTORY, ResourceLease.CONTAINER, ResourceLease.MAIN_HAND), 0L)) {
                sent.add(request.preferredItem());
                state = MaterialReservation.State.PENDING;
            }
            return new MaterialReservation(request.token(), state);
        }

        @Override public MaterialReservation status(MaterialRequest request) {
            var client = Minecraft.getInstance();
            var available = request.findAvailableItem(client.player);
            if (available == null) return new MaterialReservation(request.token(), MaterialReservation.State.PENDING);
            reset();
            if (request.source() == MaterialRequest.Source.PICK_BLOCK) {
                InventoryUtils.setPickedItemToHand(new ItemStack(available), client);
            }
            return MaterialReservation.available(request, available);
        }

        @Override public void reset() { broker.releaseOwner(id()); }
    }

    static class NextProvider implements InventoryProvider {
        int calls;
        @Override public String id() { return "fallback"; }
        @Override public MaterialReservation request(MaterialRequest request) {
            calls++;
            return new MaterialReservation(request.token(), MaterialReservation.State.UNAVAILABLE);
        }
    }

    static class Fixture extends CancelledSwapLifecycleTest.Fixture {
        final PrinterRuntime runtime = RuntimeAccess.get();
        final ActionBroker broker = new ActionBroker(runtime, new ActionManager());
        final ExternalProvider external = new ExternalProvider(broker);
        final NextProvider next = new NextProvider();
        final MaterialRequestCoordinator coordinator = new MaterialRequestCoordinator(List.of(external, next));

        Fixture() throws Exception {
            set(runtime, PrinterRuntime.class, "epoch", RuntimeEpoch.INITIAL);
            set(runtime, PrinterRuntime.class, "actionBroker", broker);
            set(player, net.minecraft.world.entity.player.Player.class, "abilities", new Abilities());
            player.containerMenu = player.inventoryMenu;
            client.level = allocate(ClientLevel.class);
        }

        void tick(int count) { for (int tick = 0; tick < count; tick++) coordinator.tick(); }

        void resetScope(String reason) throws Exception {
            var scope = new RuntimeScope();
            scope.register(broker);
            scope.register(coordinator);
            var nextEpoch = runtime.epoch().next();
            var event = new RuntimeEvent.EpochChanged(runtime.epoch(), nextEpoch, reason);
            set(runtime, PrinterRuntime.class, "epoch", nextEpoch);
            scope.changeEpoch(event);
        }
    }

}
//#endif
