package me.aleksilassila.litematica.printer.integration.litematica;

import fi.dy.masa.litematica.schematic.container.LitematicaBlockStateContainer;
import fi.dy.masa.litematica.selection.Box;
import fi.dy.masa.litematica.util.ReplaceBehavior;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class ProgressPlacementTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void resolvesRotatedPositionsAndStatesAcrossNegativeChunkBoundary() {
        BlockState north = Blocks.OAK_STAIRS.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);
        var container = new LitematicaBlockStateContainer(3, 1, 1);
        container.set(0, 0, 0, north);
        container.set(1, 0, 0, Blocks.STRUCTURE_VOID.defaultBlockState());
        container.set(2, 0, 0, Blocks.STONE.defaultBlockState());
        var first = new BlockPos(-1, 0, -2);
        var last = new BlockPos(-1, 0, 0);
        var region = new ProgressPlacement.Region(new Box(last, first, "rotated"), container, first,
                new BlockPos(0, 0, 1), new BlockPos(-1, 0, 0), Mirror.NONE, Mirror.NONE, Rotation.CLOCKWISE_90);
        var negative = new BlockState[4096];
        var positive = new BlockState[4096];
        region.readSection(negative, -16, 0, -16, ReplaceBehavior.ALL);
        region.readSection(positive, -16, 0, 0, ReplaceBehavior.ALL);

        BlockState expected = negative[(14 << 4) + 15];
        assertEquals(Direction.EAST, expected.getValue(BlockStateProperties.HORIZONTAL_FACING));
        assertNotSame(north, expected);
        assertNull(negative[(15 << 4) + 15]);
        assertSame(Blocks.STONE.defaultBlockState(), positive[15]);
    }

    @Test
    void overlapsResolveOneStateAndFollowTheProjectionReplaceBehavior() {
        var container = new LitematicaBlockStateContainer(2, 1, 1);
        container.set(0, 0, 0, Blocks.DIRT.defaultBlockState());
        container.set(1, 0, 0, Blocks.CAVE_AIR.defaultBlockState());
        var region = new ProgressPlacement.Region(new Box(BlockPos.ZERO, new BlockPos(1, 0, 0), "overlay"),
                container, BlockPos.ZERO, new BlockPos(1, 0, 0), new BlockPos(0, 0, 1),
                Mirror.NONE, Mirror.NONE, Rotation.NONE);

        var expected = new BlockState[4096];
        expected[0] = Blocks.STONE.defaultBlockState();
        expected[1] = Blocks.STONE.defaultBlockState();
        region.readSection(expected, 0, 0, 0, ReplaceBehavior.NONE);
        assertSame(Blocks.STONE.defaultBlockState(), expected[0]);
        assertSame(Blocks.STONE.defaultBlockState(), expected[1]);
        region.readSection(expected, 0, 0, 0, ReplaceBehavior.WITH_NON_AIR);
        assertSame(Blocks.DIRT.defaultBlockState(), expected[0]);
        assertSame(Blocks.STONE.defaultBlockState(), expected[1]);
        region.readSection(expected, 0, 0, 0, ReplaceBehavior.ALL);
        assertSame(Blocks.DIRT.defaultBlockState(), expected[0]);
        assertNull(expected[1]);
    }
}
