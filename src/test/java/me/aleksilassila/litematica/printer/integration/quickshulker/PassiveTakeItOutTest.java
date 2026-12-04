//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequestCoordinator;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialReservation;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialReservation.State;
import me.aleksilassila.litematica.printer.integration.inventory.TakeItOutAdapter;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PassiveTakeItOutTest {
    @BeforeAll static void bootstrap() throws Exception { CancelledSwapLifecycleTest.bootstrap(); }

    @Test void aMatchingNativeDeliveryPreventsADuplicateWithoutAcquiringTheInventory() throws Exception {
        try (var fixture = new MaterialRequestFixture.Fixture()) {
            var nativeRequest = new AtomicReference<>(new ItemStack(Items.STONE));
            var requests = new MaterialRequestCoordinator(List.of(new TakeItOutAdapter(nativeRequest::get), fixture.next));

            assertEquals(State.PENDING, requests.request(Items.STONE, MaterialRequest.Source.PRINT).state());
            assertFalse(requests.blocksPrinterWhilePending());
            assertFalse(fixture.broker.isResourceHeld(ResourceLease.INVENTORY));
            assertEquals(0, fixture.next.calls);

            var arriving = new ItemStack(Items.STONE, 64);
            fixture.player.inventory.setItem(10, arriving);
            nativeRequest.set(ItemStack.EMPTY);
            requests.tick();
            assertFalse(requests.isBusy());
            assertEquals(0, fixture.next.calls);
            assertSame(arriving, fixture.player.inventory.getItem(10));
        }
    }

    @Test void aDifferentNativeRequestDoesNotBlockOurProvidersOrChangeItsMarker() throws Exception {
        try (var fixture = new MaterialRequestFixture.Fixture()) {
            var awaiting = new ItemStack(Items.DIRT);
            var nativeRequest = new AtomicReference<>(awaiting);
            var requests = new MaterialRequestCoordinator(List.of(new TakeItOutAdapter(nativeRequest::get), fixture.next));

            assertEquals(State.UNAVAILABLE, requests.request(Items.STONE, MaterialRequest.Source.BEDROCK).state());
            assertEquals(1, fixture.next.calls);
            requests.reset();
            assertSame(awaiting, nativeRequest.get());
        }
    }

    @Test void aPartialNativeDeliveryLeavesTheRemainderToTheEnabledSources() throws Exception {
        try (var fixture = new MaterialRequestFixture.Fixture()) {
            var nativeRequest = new AtomicReference<>(new ItemStack(Items.PISTON));
            var requests = new MaterialRequestCoordinator(List.of(new TakeItOutAdapter(nativeRequest::get), fixture.next));

            assertEquals(State.PENDING, requests.request(Items.PISTON, 2, MaterialRequest.Source.BEDROCK).state());
            fixture.player.inventory.setItem(10, new ItemStack(Items.PISTON));
            nativeRequest.set(ItemStack.EMPTY);
            requests.tick();

            assertFalse(requests.isBusy());
            assertEquals(1, fixture.next.calls);
            assertEquals(1, fixture.player.inventory.getItem(10).getCount());
        }
    }

    @Test void aMatchingNativeDeliveryAlsoProtectsTheCarriedBoxFallback() throws Exception {
        try (var fixture = new MaterialRequestFixture.Fixture()) {
            var nativeRequest = new AtomicReference<>(new ItemStack(Items.STONE));
            var box = new CarriedBox();
            var requests = new MaterialRequestCoordinator(List.of(new TakeItOutAdapter(nativeRequest::get), fixture.next, box));

            assertEquals(State.PENDING, requests.requestFromCarriedBox(Items.STONE).state());
            assertEquals(0, box.calls, "The native request already sent must prevent a second withdrawal");
            assertFalse(requests.blocksPrinterWhilePending());

            fixture.player.inventory.setItem(10, new ItemStack(Items.STONE, 64));
            nativeRequest.set(ItemStack.EMPTY);
            requests.tick();
            assertFalse(requests.isBusy());
            assertEquals(0, box.calls);
            assertEquals(0, fixture.next.calls);
        }
    }

    @Test void anAbandonedNativeDeliveryFallsThroughToTheCarriedBoxOnly() throws Exception {
        try (var fixture = new MaterialRequestFixture.Fixture()) {
            var nativeRequest = new AtomicReference<>(new ItemStack(Items.STONE));
            var box = new CarriedBox();
            var requests = new MaterialRequestCoordinator(List.of(new TakeItOutAdapter(nativeRequest::get), fixture.next, box));

            assertEquals(State.PENDING, requests.requestFromCarriedBox(Items.STONE).state());
            assertEquals(0, box.calls);
            nativeRequest.set(ItemStack.EMPTY);
            requests.tick();
            assertTrue(requests.isBusy());
            assertEquals(1, box.calls);
            assertEquals(0, fixture.next.calls);
        }
    }

    private static final class CarriedBox extends MaterialRequestFixture.NextProvider {
        @Override public boolean supportsCarriedBoxFallback() { return true; }

        @Override public MaterialReservation request(MaterialRequest request) {
            calls++;
            return new MaterialReservation(request.token(), State.PENDING);
        }
    }
}
//#endif
