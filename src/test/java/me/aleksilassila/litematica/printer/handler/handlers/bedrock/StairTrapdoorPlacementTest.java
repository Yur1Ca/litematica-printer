//#if MC == 260100 || MC == 260300
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.guide.Guides;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.printer.action.ClickAction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;

import static net.minecraft.world.level.block.state.properties.BlockStateProperties.*;
import static org.junit.jupiter.api.Assertions.*;

class StairTrapdoorPlacementTest {
    private static final BlockPos POS = new BlockPos(0, 64, 0);
    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    static class PlacementLevel extends BedrockPlacementRegressionTest.TestLevel {
        @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
    }

    @ParameterizedTest
    @EnumSource(value = Direction.class, names = {"NORTH", "SOUTH", "EAST", "WEST"})
    void vanillaResolvesTheRequestedHalfAndFacingWithAndWithoutSupport(Direction facing) throws Exception {
        boolean air = Configs.Print.PLACE_IN_AIR.getBooleanValue();
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            var level = f.allocate(PlacementLevel.class);
            level.blocks = f.level.blocks;
            var guides = new Guides();
            for (var block : List.of(Blocks.OAK_STAIRS, Blocks.OAK_TRAPDOOR)) {
                for (Half half : Half.values()) {
                    var goal = block.defaultBlockState().setValue(HALF, half).setValue(HORIZONTAL_FACING, facing);
                    f.setSchematicTarget(POS, goal);
                    Direction vertical = half == Half.TOP ? Direction.UP : Direction.DOWN;
                    for (Direction side : Direction.values()) {
                        boolean inAir = side == vertical.getOpposite();
                        Configs.Print.PLACE_IN_AIR.setBooleanValue(inAir);
                        level.blocks.clear();
                        if (!inAir) f.setCurrentState(POS.relative(side), Blocks.STONE.defaultBlockState());
                        var action = guides.buildAction(f.context(POS)).orElseThrow();
                        var support = action.getValidSide(level, POS);
                        if (side.getAxis().isHorizontal() && block == Blocks.OAK_TRAPDOOR && side != facing.getOpposite()) {
                            assertNull(support);
                            continue;
                        }
                        assertEquals(inAir ? vertical : side, support);
                        var clicked = inAir ? POS : POS.relative(support);
                        var face = support.getOpposite();
                        var hit = Vec3.atCenterOf(clicked).relative(face, 0.5).add(action.getSides().get(support).scale(0.5));
                        var context = new BlockPlaceContext(level, null, InteractionHand.MAIN_HAND,
                                block.asItem().getDefaultInstance(), new BlockHitResult(hit, face, clicked, false)) {
                            @Override public Direction getHorizontalDirection() {
                                return Direction.fromYRot(action.getPlayerLook().yaw);
                            }
                        };
                        assertEquals(POS, context.getClickedPos());
                        assertEquals(goal, block.getStateForPlacement(context));
                    }
                }
            }
        } finally {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(air);
        }
    }

    @Test void newLateralFacesKeepTheExistingFloorAndAvoidUsingDevices() throws Exception {
        boolean air = Configs.Print.PLACE_IN_AIR.getBooleanValue();
        boolean sneak = Configs.Print.PRINT_FORCED_SNEAK.getBooleanValue();
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            var useShift = Class.forName("me.aleksilassila.litematica.printer.handler.handlers.print.PrintPlacementPlan")
                    .getDeclaredMethod("getUseShift", SchematicBlockContext.class, Action.class, Direction.class, Item[].class);
            useShift.setAccessible(true);
            Configs.Print.PRINT_FORCED_SNEAK.setBooleanValue(false);
            var guides = new Guides();
            for (var block : List.of(Blocks.OAK_STAIRS, Blocks.OAK_TRAPDOOR)) {
                Configs.Print.PLACE_IN_AIR.setBooleanValue(false);
                f.setSchematicTarget(POS, block.defaultBlockState().setValue(HALF, Half.BOTTOM)
                        .setValue(HORIZONTAL_FACING, Direction.NORTH));
                f.setCurrentState(POS.south(), Blocks.STONE.defaultBlockState());
                f.setCurrentState(POS.below(), Blocks.STONE.defaultBlockState());
                var context = f.context(POS);
                var action = guides.buildAction(context).orElseThrow();
                var items = action.getRequiredItems(block);
                assertEquals(Direction.DOWN, action.getValidSide(f.level, POS));
                assertEquals(false, useShift.invoke(null, context, action, Direction.DOWN, items));
                f.level.blocks.remove(POS.below());
                var ice = new Action().setItem(Items.ICE).setRequiresSupport();
                assertEquals(false, useShift.invoke(null, context, ice, Direction.SOUTH, ice.getRequiredItems(block)));
                for (var support : List.of(Blocks.DAYLIGHT_DETECTOR, Blocks.DECORATED_POT, Blocks.RESPAWN_ANCHOR)) {
                    f.setCurrentState(POS.south(), support.defaultBlockState());
                    assertEquals(Direction.SOUTH, action.getValidSide(f.level, POS));
                    assertEquals(true, useShift.invoke(null, context, action, Direction.SOUTH, items));
                }
                Configs.Print.PLACE_IN_AIR.setBooleanValue(true);
                var inAir = guides.buildAction(context).orElseThrow();
                assertEquals(false, useShift.invoke(null, context, inAir, inAir.getValidSide(f.level, POS), items));
            }
        } finally {
            Configs.Print.PLACE_IN_AIR.setBooleanValue(air);
            Configs.Print.PRINT_FORCED_SNEAK.setBooleanValue(sneak);
        }
    }

    @Test void protectedIronTrapdoorNeverEntersFullGuideBreakQueue() throws Exception {
        boolean old = Configs.Print.BREAK_WRONG_STATE_BLOCK.getBooleanValue();
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(true);
            Configs.Print.PRINT_ICE_FOR_WATER.setBooleanValue(false);
            var goal = Blocks.IRON_TRAPDOOR.defaultBlockState()
                    .setValue(HORIZONTAL_FACING, Direction.NORTH)
                    .setValue(POWERED, true).setValue(OPEN, true).setValue(WATERLOGGED, true);
            f.setSchematicTarget(POS, goal);
            f.setCurrentState(POS, goal.setValue(HORIZONTAL_FACING, Direction.SOUTH));
            assertTrue(new Guides().buildAction(f.context(POS), pos -> true).isEmpty());
            assertFalse(f.runtime.interactionUtils().isBreakPending(POS));
        } finally {
            Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(old);
        }
    }

    @Test void manualTogglePreservesWaterAndPowerButCannotFixWrongGeometry() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            var guides = new Guides();
            var goal = Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(WATERLOGGED, true).setValue(POWERED, true);
            var open = goal.cycle(OPEN);
            f.setSchematicTarget(POS, goal);
            f.setCurrentState(POS, open);
            assertInstanceOf(ClickAction.class, guides.buildAction(f.context(POS)).orElseThrow());
            f.setCurrentState(POS, open.cycle(HALF));
            assertTrue(guides.buildAction(f.context(POS)).isEmpty());
            f.setCurrentState(POS, open.cycle(HORIZONTAL_FACING));
            assertTrue(guides.buildAction(f.context(POS)).isEmpty());
        }
    }
}
//#endif
