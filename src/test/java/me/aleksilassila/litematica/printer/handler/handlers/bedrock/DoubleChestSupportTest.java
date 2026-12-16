package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.guide.Guides;
import me.aleksilassila.litematica.printer.printer.PrinterUtils;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.properties.ChestType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DoubleChestSupportTest {
    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @ParameterizedTest @EnumSource(value = Direction.class, names = {"NORTH", "SOUTH", "EAST", "WEST"})
    void startFromTheOnlySupportedHalfThenJoinTheSingleChest(Direction facing) throws Exception {
        boolean air = Configs.Print.PLACE_IN_AIR.getBooleanValue();
        try (var f = new BedrockPlacementRegressionTest.Fixture()) {
            var world = f.allocate(LilyPadQueueRegressionTest.SurfaceLevel.class);
            var schematic = f.allocate(RailRepairRegressionTest.Schematic.class);
            var guides = new Guides();
            var lower = new BlockPos(3, 64, 0);
            var lateral = facing.getAxis() == Direction.Axis.Z ? Direction.EAST : Direction.SOUTH;
            var higher = lower.relative(lateral);
            var lowerType = facing.getClockWise() == lateral ? ChestType.LEFT : ChestType.RIGHT;
            for (var block : List.of(Blocks.CHEST, Blocks.TRAPPED_CHEST)) {
                var single = block.defaultBlockState().setValue(ChestBlock.FACING, facing);
                var goal = single.setValue(ChestBlock.TYPE, lowerType);
                var other = single.setValue(ChestBlock.TYPE, lowerType.getOpposite());
                schematic.states = Map.of(lower, goal, higher, other);
                world.blocks = new HashMap<>();
                world.blocks.put(higher.below(), Blocks.STONE.defaultBlockState());
                var second = new SchematicBlockContext(f.client, world, schematic, higher);
                Configs.Print.PLACE_IN_AIR.setBooleanValue(true);
                assertTrue(guides.buildAction(second).isEmpty());
                Configs.Print.PLACE_IN_AIR.setBooleanValue(false);
                schematic.states = Map.of(lower, single, higher, other);
                assertTrue(guides.buildAction(second).isEmpty());
                schematic.states = Map.of(lower, goal, higher, other);
                world.blocks.remove(higher.below());
                assertTrue(guides.buildAction(second).isEmpty());
                world.blocks.put(higher.below(), Blocks.STONE.defaultBlockState());
                world.blocks.put(lower.above(), Blocks.STONE.defaultBlockState());
                assertTrue(guides.buildAction(second).isEmpty());
                world.blocks.remove(lower.above());
                // An unrelated horizontal chest cannot be clicked to start a new pair.
                world.blocks.put(lower.relative(lateral.getOpposite()), single);
                var first = guides.buildAction(second).orElseThrow();
                assertEquals(Direction.DOWN, first.getValidSide(world, higher));
                var item = (BlockItem) block.asItem();
                var click = PrinterUtils.placementInTargetCell(world, f.client.player, higher, higher.below(),
                        Direction.UP, item.getDefaultInstance(), item, first.getPlayerLook(), first.getShift());
                assertNotNull(click);
                assertEquals(single, block.getStateForPlacement(click));
                world.blocks.put(higher, single);
                var join = guides.buildAction(new SchematicBlockContext(f.client, world, schematic, lower)).orElseThrow();
                assertEquals(lateral, join.getValidSide(world, lower));
                var next = PrinterUtils.placementInTargetCell(world, f.client.player, lower, higher,
                        lateral.getOpposite(), item.getDefaultInstance(), item, join.getPlayerLook(), join.getShift());
                assertNotNull(next);
                assertEquals(goal, block.getStateForPlacement(next));
            }
        } finally {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(air);
        }
    }
}
