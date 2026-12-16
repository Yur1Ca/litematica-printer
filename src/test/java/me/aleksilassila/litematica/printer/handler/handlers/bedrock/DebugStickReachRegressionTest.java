//#if MC == 260100 || MC == 260300
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.guides.IronTrapdoorDebugGuide;
import me.aleksilassila.litematica.printer.printer.action.IronTrapdoorDebugAction;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DebugStickReachRegressionTest {
    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    static class Operator extends BedrockPlacementRegressionTest.TestPlayer {
        boolean permitted;
        @Override public boolean canUseGameMasterBlocks() { return permitted; }
        @Override public double blockInteractionRange() { return 4.5D; }
    }

    @Test void checkReachBeforeAcquisitionAndRevocationBeforeDispatch() throws Exception {
        var option = Configs.Print.PRINT_IRON_TRAPDOOR_DEBUG_STICK;
        boolean old = option.getBooleanValue();
        try (var f = new WaterSupportRegressionTest.WaterFixture()) {
            var player = f.allocate(Operator.class);
            player.inventory = f.client.player.getInventory();
            var abilities = new Abilities();
            abilities.instabuild = true;
            BedrockPlacementRegressionTest.set(player, Player.class, "abilities", abilities);
            BedrockPlacementRegressionTest.set(player, Entity.class, "level", f.level);
            BedrockPlacementRegressionTest.set(player, Entity.class, "position", new Vec3(0.5, 64, 0.5));
            BedrockPlacementRegressionTest.set(player, Entity.class, "eyeHeight", 1.5F);
            f.client.player = player;
            player.permitted = true;
            option.setBooleanValue(true);
            var before = Blocks.IRON_TRAPDOOR.defaultBlockState();
            var goal = before.cycle(BlockStateProperties.OPEN);
            var near = new BlockPos(1, 64, 0);
            var far = new BlockPos(8, 64, 0);
            for (var pos : new BlockPos[]{near, far}) {
                f.setCurrentState(pos, before);
                f.setSchematicTarget(pos, goal);
            }
            assertFalse(new IronTrapdoorDebugGuide(f.context(far)).buildAction(BlockMatchResult.WRONG_STATE).hasAction());
            var context = f.context(near);
            var result = new IronTrapdoorDebugGuide(context).buildAction(BlockMatchResult.WRONG_STATE);
            var action = assertInstanceOf(IronTrapdoorDebugAction.class, result.action());
            player.inventory.setItem(0, IronTrapdoorDebugAction.stackFor(BlockStateProperties.OPEN));
            assertTrue(action.canSend(context));
            player.permitted = false;
            assertFalse(action.canPrepare(context));
            assertFalse(action.canSend(context));
            player.permitted = true;
            option.setBooleanValue(false);
            assertFalse(action.canSend(context));
            option.setBooleanValue(true);
            assertTrue(action.canSend(context));
            abilities.instabuild = false;
            assertFalse(action.canSend(context));
        } finally {
            option.setBooleanValue(old);
        }
    }
}
//#endif
