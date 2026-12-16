//#if MC == 260100 || MC == 260300
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.guides.NetherPortalGuide;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StateAdjustmentGuardRegressionTest {
    private static final BlockPos POS = new BlockPos(0, 64, 0);
    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @Test void portalIgnitionRequiresSchematicAxisAndEmptyInterior() throws Exception {
        //#if MC >= 260300
        //$$ var obsidian = net.minecraft.core.registries.BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.OBSIDIAN);
        //$$ var oldTags = obsidian.tags().toList();
        //$$ var portalTags = new java.util.ArrayList<>(oldTags);
        //$$ if (!portalTags.contains(net.minecraft.tags.BlockTags.NETHER_PORTAL_FRAME)) {
        //$$     portalTags.add(net.minecraft.tags.BlockTags.NETHER_PORTAL_FRAME);
        //$$ }
        //$$ WaterSupportRegressionTest.WaterFixture.bindTags(obsidian, portalTags);
        //#endif
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            var goal = Blocks.NETHER_PORTAL.defaultBlockState()
                    .setValue(BlockStateProperties.HORIZONTAL_AXIS, Direction.Axis.X);
            f.setSchematicTarget(POS, goal);
            buildPortalFrame(f, Direction.SOUTH);
            assertFalse(new NetherPortalGuide(f.context(POS))
                    .buildAction(BlockMatchResult.MISSING).hasAction());
            f.setSchematicTarget(POS, goal.setValue(BlockStateProperties.HORIZONTAL_AXIS, Direction.Axis.Z));
            assertTrue(new NetherPortalGuide(f.context(POS))
                    .buildAction(BlockMatchResult.MISSING).hasAction());
            f.setCurrentState(POS.south(), goal.setValue(BlockStateProperties.HORIZONTAL_AXIS, Direction.Axis.Z));
            assertFalse(new NetherPortalGuide(f.context(POS))
                    .buildAction(BlockMatchResult.MISSING).hasAction());
            buildPortalFrame(f, Direction.EAST);
            f.setSchematicTarget(POS, goal);
            assertTrue(new NetherPortalGuide(f.context(POS))
                    .buildAction(BlockMatchResult.MISSING).hasAction());
            f.setSchematicTarget(POS.above(), goal);
            assertFalse(new NetherPortalGuide(f.context(POS.above()))
                    .buildAction(BlockMatchResult.MISSING).hasAction());
            // Obstructions must not be ignited even on the correct axis.
            f.setCurrentState(POS.east().above(), Blocks.STONE.defaultBlockState());
            assertFalse(new NetherPortalGuide(f.context(POS))
                    .buildAction(BlockMatchResult.MISSING).hasAction());

            // At a shared bottom cell vanilla chooses X. Z can still use its other bottom cell.
            buildPortalFrame(f, Direction.EAST);
            addPortalFrame(f, Direction.SOUTH);
            assertTrue(new NetherPortalGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
            var zGoal = goal.setValue(BlockStateProperties.HORIZONTAL_AXIS, Direction.Axis.Z);
            f.setSchematicTarget(POS, zGoal);
            f.setSchematicTarget(POS.south(), zGoal);
            assertFalse(new NetherPortalGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
            assertTrue(new NetherPortalGuide(f.context(POS.south())).buildAction(BlockMatchResult.MISSING).hasAction());
            f.setCurrentState(POS.east(), goal);
            assertTrue(new NetherPortalGuide(f.context(POS)).buildAction(BlockMatchResult.MISSING).hasAction());
        }
        //#if MC >= 260300
        //$$ finally {
        //$$     WaterSupportRegressionTest.WaterFixture.bindTags(obsidian, oldTags);
        //$$ }
        //#endif
    }

    private static void buildPortalFrame(WaterSupportRegressionTest.WaterFixture f, Direction horizontal) {
        f.level.blocks.clear();
        addPortalFrame(f, horizontal);
    }

    private static void addPortalFrame(WaterSupportRegressionTest.WaterFixture f, Direction horizontal) {
        for (int x = -1; x <= 2; x++) {
            for (int y = -1; y <= 3; y++) {
                if (x == -1 || x == 2 || y == -1 || y == 3) {
                    f.setCurrentState(POS.relative(horizontal, x).offset(0, y, 0), Blocks.OBSIDIAN.defaultBlockState());
                }
            }
        }
    }
}
//#endif
