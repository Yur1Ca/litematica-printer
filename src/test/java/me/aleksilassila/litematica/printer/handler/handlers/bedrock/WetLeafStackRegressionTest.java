//#if MC == 260100 || MC == 260300
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.guide.Guides;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WetLeafStackRegressionTest {
    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @Test void unsupportedNaturalLeavesNeverFallBackToPersistentPlacement() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            var abilities = new Abilities();
            BedrockPlacementRegressionTest.set(f.client.player, Player.class, "abilities", abilities);
            var pos = new BlockPos(0, 64, 0);
            var goal = Blocks.OAK_LEAVES.defaultBlockState()
                    .setValue(LeavesBlock.PERSISTENT, false).setValue(LeavesBlock.DISTANCE, 7);
            f.setSchematicTarget(pos, goal);
            var missing = me.aleksilassila.litematica.printer.enums.BlockMatchResult.MISSING;
            assertTrue(new me.aleksilassila.litematica.printer.guide.guides.LeavesGuide(f.context(pos))
                    .buildAction(missing).skipOtherGuide());
            abilities.instabuild = true;
            assertTrue(new me.aleksilassila.litematica.printer.guide.guides.LeavesGuide(f.context(pos))
                    .buildAction(missing).skipOtherGuide());
        }
    }

    @Test void naturalLeafItemCannotSatisfyWetPersistentLeafGoal() throws Exception {
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            var abilities = new Abilities();
            abilities.instabuild = true;
            BedrockPlacementRegressionTest.set(f.client.player, Player.class, "abilities", abilities);
            Configs.Print.PRINT_ICE_FOR_WATER.setBooleanValue(false);
            var pos = new BlockPos(0, 64, 0);
            var wet = Blocks.OAK_LEAVES.defaultBlockState()
                    .setValue(LeavesBlock.PERSISTENT, true)
                    .setValue(BlockStateProperties.WATERLOGGED, true);
            var natural = new ItemStack(Blocks.OAK_LEAVES.asItem());
            natural.set(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY.with(LeavesBlock.PERSISTENT, false));
            f.client.player.getInventory().setItem(0, natural);
            f.setSchematicTarget(pos, wet);
            f.setCurrentState(pos, Blocks.WATER.defaultBlockState());
            var action = new Guides().buildAction(f.context(pos)).orElseThrow();
            var predicate = action.getRequiredStackPredicate();
            assertNotNull(predicate);
            assertFalse(predicate.test(natural));
            assertTrue(predicate.test(new ItemStack(Blocks.OAK_LEAVES.asItem())));
            assertNotNull(action.getRequiredCreativeStack());
            assertTrue(predicate.test(action.getRequiredCreativeStack()));
        }
    }
}
//#endif
