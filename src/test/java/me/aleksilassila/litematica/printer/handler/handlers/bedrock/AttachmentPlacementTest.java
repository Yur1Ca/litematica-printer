package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.guide.Guides;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static net.minecraft.world.level.block.state.properties.BlockStateProperties.*;
import static org.junit.jupiter.api.Assertions.*;

class AttachmentPlacementTest {
    private static final BlockPos POS = new BlockPos(3, 64, 0);

    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void cocoaBetweenTwoLogsFacesTheRequestedLog(boolean air) throws Exception {
        var log = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.JUNGLE_LOG);
        var old = log.tags().toList();
        var tags = new ArrayList<>(old);
        //#if MC >= 260100
        tags.add(BlockTags.SUPPORTS_COCOA);
        //#else
        //$$ tags.add(BlockTags.JUNGLE_LOGS);
        //#endif
        var bind = Holder.Reference.class.getDeclaredMethod("bindTags", Collection.class);
        bind.setAccessible(true);
        try (var f = new Fixture(air)) {
            bind.invoke(log, tags);
            f.level.blocks.put(POS.east(), Blocks.JUNGLE_LOG.defaultBlockState());
            f.level.blocks.put(POS.west(), Blocks.JUNGLE_LOG.defaultBlockState());
            var goal = Blocks.COCOA.defaultBlockState().setValue(CocoaBlock.FACING, Direction.EAST);
            assertEquals(goal, f.place(goal));
            f.level.blocks.remove(POS.east());
            assertTrue(f.plan(goal).isEmpty());
        } finally {
            bind.invoke(log, old);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void onlyAddsRequestedMissingFacesBesideAnUnwantedWestWall(boolean air) throws Exception {
        try (var f = new Fixture(air)) {
            for (var block : List.of(Blocks.VINE, Blocks.GLOW_LICHEN)) {
                f.level.blocks.clear();
                for (var side : Direction.Plane.HORIZONTAL) f.level.blocks.put(POS.relative(side), Blocks.STONE.defaultBlockState());
                var east = block.defaultBlockState().setValue(EAST, true);
                assertEquals(east, f.place(east));
                var north = block.defaultBlockState().setValue(NORTH, true);
                f.level.blocks.put(POS, north);
                var both = north.setValue(EAST, true);
                assertEquals(!air, Boolean.TRUE.equals(f.plan(both).orElseThrow().getShift()));
                assertEquals(both, f.place(both));
                f.level.blocks.remove(POS.west());
                assertEquals(both, f.place(both.setValue(WEST, true)));
                f.level.blocks.remove(POS.east());
                assertTrue(f.plan(both).isEmpty());
                f.level.blocks.put(POS, both);
                assertTrue(f.plan(north).isEmpty());
            }
        }
    }

    @Test void hangingVineCanExtendFromAnUpperVineInsteadOfAttachingToAnotherWall() throws Exception {
        try (var f = new Fixture(true)) {
            var east = Blocks.VINE.defaultBlockState().setValue(EAST, true);
            f.level.blocks.put(POS.above(), east);
            f.level.blocks.put(POS.west(), Blocks.STONE.defaultBlockState());
            assertEquals(east, f.place(east));
        }
    }

    private static final class Fixture extends BedrockPlacementRegressionTest.Fixture {
        private final boolean old = Configs.Print.PLACE_IN_AIR.getBooleanValue();
        private final RailRepairRegressionTest.Schematic schematic = allocate(RailRepairRegressionTest.Schematic.class);

        Fixture(boolean air) throws Exception { Configs.Print.PLACE_IN_AIR.setBooleanValue(air); }

        Optional<Action> plan(BlockState goal) {
            schematic.states = Map.of(POS, goal);
            return new Guides().buildAction(new SchematicBlockContext(client, level, schematic, POS));
        }

        BlockState place(BlockState goal) {
            var action = plan(goal).orElseThrow();
            var side = action.getValidSide(level, POS);
            var clicked = action.clicksSupportBlock() ? POS.relative(side) : POS;
            var face = side.getOpposite();
            var hit = new BlockHitResult(Vec3.atCenterOf(clicked).relative(face, 0.5), face, clicked, false);
            var look = action.getPlayerLook();
            client.player.setYRot(look == null ? Direction.WEST.toYRot() : look.yaw);
            client.player.setXRot(look == null ? 0 : look.pitch);
            var placement = new BlockPlaceContext(client.player, InteractionHand.MAIN_HAND,
                    goal.getBlock().asItem().getDefaultInstance(), hit);
            assertEquals(POS, placement.getClickedPos());
            return goal.getBlock().getStateForPlacement(placement);
        }

        @Override public void close() throws Exception {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(old);
            super.close();
        }
    }
}
