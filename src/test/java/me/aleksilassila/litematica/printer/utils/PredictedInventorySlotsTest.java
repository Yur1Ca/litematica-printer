package me.aleksilassila.litematica.printer.utils;

import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PredictedInventorySlotsTest {
    private static final int HOTBAR_SLOT = 1;
    private static final int BACKPACK_SLOT = 9;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        //#if MC >= 260100
        net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS
                //#if MC >= 260300
                //$$ .build(net.minecraft.data.registries.VanillaRegistries.createWorldLookup()).forEach(p -> p.apply());
                //#else
                .build(net.minecraft.data.registries.VanillaRegistries.createLookup()).forEach(p -> p.apply());
                //#endif
        //#endif
    }

    @Test
    void earlierHotbarUpdateConflictsAfterPredictingBricks() {
        var slots = new PredictedInventorySlots();
        slots.predict(HOTBAR_SLOT, new ItemStack(Items.BRICKS, 6));

        assertFalse(slots.observe(HOTBAR_SLOT, new ItemStack(Items.BRICKS, 4)));
        assertTrue(slots.observe(HOTBAR_SLOT, new ItemStack(Items.SANDSTONE, 7)));
        assertTrue(slots.isConflicted());

        slots.observe(HOTBAR_SLOT, new ItemStack(Items.BRICKS, 4));
        assertTrue(slots.isConflicted(), "An ordinary matching slot packet is not a recovery receipt");
    }

    @Test
    void snapshotCanConflictOnSwapSourceEvenWhenTheHotbarMatches() {
        var slots = new PredictedInventorySlots();
        slots.predict(HOTBAR_SLOT, new ItemStack(Items.BRICKS, 6));
        slots.predict(BACKPACK_SLOT, new ItemStack(Items.SANDSTONE, 5));

        assertFalse(slots.observe(0, new ItemStack(Items.PISTON, 4)));
        assertFalse(slots.observe(HOTBAR_SLOT, new ItemStack(Items.BRICKS, 4)));
        assertTrue(slots.observe(BACKPACK_SLOT, new ItemStack(Items.BRICKS, 8)));
        assertTrue(slots.isConflicted());
    }

    @Test
    void anAuthoritativePlayerSnapshotCanFinishARecoveredSwapWithoutASecondRequest() {
        var slots = new PredictedInventorySlots();
        var bricks = new ItemStack(Items.BRICKS, 6);
        var sandstone = new ItemStack(Items.SANDSTONE, 7);
        slots.predict(HOTBAR_SLOT, bricks);
        slots.predict(BACKPACK_SLOT, sandstone);
        slots.bindPlacement(150);

        assertTrue(slots.observe(HOTBAR_SLOT, sandstone));
        slots.reconcileFullSnapshot(slot -> slot == HOTBAR_SLOT ? bricks : null);
        assertTrue(slots.isConflicted(), "The snapshot must include both ends of the swap");
        slots.reconcileFullSnapshot(slot -> bricks);
        assertTrue(slots.isConflicted(), "Fixing only the selected slot does not reconcile the source");

        slots.reconcileFullSnapshot(slot -> slot == HOTBAR_SLOT ? bricks.copyWithCount(5) : sandstone);
        assertFalse(slots.isConflicted());
        assertTrue(slots.isWatching());
        slots.acknowledgePlacement(149);
        assertTrue(slots.isWatching());
        slots.acknowledgePlacement(150);
        assertFalse(slots.isWatching());
    }

    @Test
    void matchingItemAndComponentsIgnoreCountButDetectAComponentChange() {
        var slots = new PredictedInventorySlots();
        var named = new ItemStack(Items.STONE, 12);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("original"));
        slots.predict(BACKPACK_SLOT, named);

        var remaining = named.copy();
        remaining.setCount(7);
        assertFalse(slots.observe(BACKPACK_SLOT, remaining));
        assertFalse(slots.isConflicted());
        remaining.set(DataComponents.CUSTOM_NAME, Component.literal("different"));
        assertTrue(slots.observe(BACKPACK_SLOT, remaining));
        assertTrue(slots.isConflicted());
    }

    @Test
    void laterPredictionReplacesTheEarlierExpectation() {
        var slots = new PredictedInventorySlots();
        slots.predict(HOTBAR_SLOT, new ItemStack(Items.SANDSTONE, 7));
        slots.predict(HOTBAR_SLOT, new ItemStack(Items.BRICKS, 6));

        assertFalse(slots.observe(HOTBAR_SLOT, new ItemStack(Items.BRICKS, 4)));
        assertFalse(slots.isConflicted());
        assertTrue(slots.observe(HOTBAR_SLOT, new ItemStack(Items.SANDSTONE, 7)));
    }

    @Test
    void earlierPlacementAckKeepsPredictionsAndLaterAckCannotClearAConflict() {
        var slots = new PredictedInventorySlots();
        slots.predict(HOTBAR_SLOT, new ItemStack(Items.BRICKS, 6));
        slots.bindPlacement(150);

        slots.acknowledgePlacement(149);
        assertTrue(slots.observe(HOTBAR_SLOT, new ItemStack(Items.SANDSTONE, 7)));

        slots.acknowledgePlacement(151);
        assertTrue(slots.isConflicted(), "A placement acknowledgment does not repair stale inventory contents");
    }

    @Test
    void firstPlacementBindsPredictionsUntilANewSwapRequiresAnotherAck() {
        var slots = new PredictedInventorySlots();
        slots.predict(HOTBAR_SLOT, new ItemStack(Items.BRICKS, 6));
        slots.bindPlacement(150);
        slots.bindPlacement(151);
        slots.acknowledgePlacement(150);
        assertFalse(slots.observe(HOTBAR_SLOT, new ItemStack(Items.SANDSTONE, 7)));

        slots.predict(HOTBAR_SLOT, new ItemStack(Items.SANDSTONE, 7));
        slots.bindPlacement(152);
        slots.predict(HOTBAR_SLOT, new ItemStack(Items.BRICKS, 6));
        slots.acknowledgePlacement(152);

        assertTrue(slots.observe(HOTBAR_SLOT, new ItemStack(Items.SANDSTONE, 7)),
                "The second swap had no placement bound when the first switch was acknowledged");
    }

    @Test
    void clearForgetsBothPredictionsAndConflict() {
        var slots = new PredictedInventorySlots();
        slots.predict(HOTBAR_SLOT, new ItemStack(Items.BRICKS, 6));
        slots.predict(BACKPACK_SLOT, ItemStack.EMPTY);
        assertTrue(slots.observe(HOTBAR_SLOT, ItemStack.EMPTY));

        slots.clear();

        assertFalse(slots.isConflicted());
        assertFalse(slots.observe(HOTBAR_SLOT, ItemStack.EMPTY));
        assertFalse(slots.observe(BACKPACK_SLOT, new ItemStack(Items.REDSTONE_LAMP, 4)));
        slots.predict(BACKPACK_SLOT, ItemStack.EMPTY);
        assertTrue(slots.observe(BACKPACK_SLOT, new ItemStack(Items.REDSTONE_LAMP, 4)));
    }

    @Test
    void consumingTheLastPredictedMaterialAllowsAnEmptySlotButNotAnotherItem() {
        var slots = new PredictedInventorySlots();
        slots.predict(HOTBAR_SLOT, new ItemStack(Items.BRICKS));
        slots.consumedLast(HOTBAR_SLOT);

        assertFalse(slots.observe(HOTBAR_SLOT, new ItemStack(Items.BRICKS)));
        assertFalse(slots.observe(HOTBAR_SLOT, ItemStack.EMPTY));
        assertTrue(slots.observe(HOTBAR_SLOT, new ItemStack(Items.SANDSTONE)));
    }

    @Test
    void confirmedMenuRebasesItsOwnMoveAndStillWatchesPostCloseCorrections() {
        var slots = new PredictedInventorySlots();
        var bricks = new ItemStack(Items.BRICKS, 6);
        var glass = new ItemStack(Items.GLASS, 22);
        var sandstone = new ItemStack(Items.SANDSTONE, 7);
        slots.predict(HOTBAR_SLOT, bricks);
        slots.predict(BACKPACK_SLOT, sandstone);
        assertTrue(slots.observe(HOTBAR_SLOT, sandstone));
        long generation = slots.conflictGeneration();

        assertTrue(slots.acceptConfirmedSnapshot(generation, slot -> slot == HOTBAR_SLOT ? glass : sandstone,
                slot -> slot == HOTBAR_SLOT ? bricks : null));
        assertFalse(slots.isConflicted());
        assertTrue(slots.isWatching());
        assertFalse(slots.observe(HOTBAR_SLOT, glass));
        assertTrue(slots.observe(HOTBAR_SLOT, bricks), "A different post-close server update starts a new conflict");
        assertTrue(slots.conflictGeneration() > generation);
    }

    @Test
    void confirmedMenuMustCoverEveryWatchedSlotInTheCurrentGeneration() {
        var slots = new PredictedInventorySlots();
        var bricks = new ItemStack(Items.BRICKS, 6);
        var sandstone = new ItemStack(Items.SANDSTONE, 7);
        slots.predict(HOTBAR_SLOT, bricks);
        slots.predict(BACKPACK_SLOT, sandstone);
        slots.observe(HOTBAR_SLOT, sandstone);
        long generation = slots.conflictGeneration();

        assertFalse(slots.acceptConfirmedSnapshot(generation, slot -> slot == HOTBAR_SLOT ? bricks : null, slot -> null));
        assertFalse(slots.acceptConfirmedSnapshot(generation, slot -> bricks, slot -> bricks));
        slots.predict(BACKPACK_SLOT, sandstone);
        assertFalse(slots.acceptConfirmedSnapshot(generation, slot -> slot == HOTBAR_SLOT ? bricks : sandstone, slot -> null));
        assertTrue(slots.isConflicted());
    }
}
