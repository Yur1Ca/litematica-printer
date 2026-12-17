//#if MC == 260100 || MC == 260300
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import fi.dy.masa.litematica.world.SchematicWorldHandler;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import me.aleksilassila.litematica.printer.enums.WorkingModeType;
import me.aleksilassila.litematica.printer.guide.Guides;
import me.aleksilassila.litematica.printer.guide.guides.LeavesGuide;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.WaterSupportRegressionTest.WaterFixture;
import me.aleksilassila.litematica.printer.printer.action.ActionBroker;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;
import java.util.Map;

import static me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockPlacementRegressionTest.get;
import static me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockPlacementRegressionTest.set;
import static org.junit.jupiter.api.Assertions.*;

class LeafRemovalSafetyTest {
    private static final BlockPos POS = new BlockPos(0, 64, 0);
    private static final BlockPos NEIGHBOR = POS.east();
    enum Scenario {
        STABLE_LOG, LOG_QUEUED_AFTER_LEAF, SCHEMATIC_REPLACED, SKIP_ENABLED, REPLACING_ONLY_LOG,
        SECOND_LOG_AT_SIX, SECOND_LOG_AT_SEVEN, SECOND_LOG_LOST
    }

    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @ParameterizedTest
    @EnumSource(Scenario.class)
    void creativeRemovalRequiresLiveSupportAndGoal(Scenario scenario) throws Exception {
        try (var f = new WaterFixture()) {
            var log = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.OAK_LOG);
            var tags = log.tags().toList();
            var oldWorld = get(SchematicWorldHandler.INSTANCE, SchematicWorldHandler.class, "world");
            var oldMode = Configs.Core.WORK_MODE.getOptionListValue();
            var oldFeature = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
            boolean oldWork = Configs.Core.WORK_SWITCH.getBooleanValue();
            boolean oldBlock = Configs.Print.BREAK_WRONG_BLOCK.getBooleanValue();
            boolean oldState = Configs.Print.BREAK_WRONG_STATE_BLOCK.getBooleanValue();
            boolean oldSkip = Configs.Print.PRINT_SKIP.getBooleanValue();
            var oldFilters = List.copyOf(Configs.Print.PRINT_SKIP_LIST.getStrings());
            try {
                WaterFixture.bindTags(log, List.of(BlockTags.PREVENTS_NEARBY_LEAF_DECAY));
                set(SchematicWorldHandler.INSTANCE, SchematicWorldHandler.class, "world", f.schematic);
                Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.SINGLE);
                Configs.Core.WORK_MODE_TYPE.setOptionListValue(PrintModeType.PRINTER);
                Configs.Core.WORK_SWITCH.setBooleanValue(true);
                Configs.Print.BREAK_WRONG_BLOCK.setBooleanValue(true);
                Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(true);
                Configs.Print.PRINT_SKIP.setBooleanValue(false);
                var player = f.client.player;
                player.getAbilities().instabuild = true;
                player.containerMenu = new InventoryMenu(player.getInventory(), true, player);
                set(player, Entity.class, "position", new Vec3(0.5, 64, 0.5));
                set(player, Entity.class, "eyeHeight", 1.5F);
                set(f.runtime, PrinterRuntime.class, "actionBroker", new ActionBroker(f.runtime, null));
                LeavesGuide.tickRepairs(f.level, f.schematic);
                exercise(f, scenario);
            } finally {
                LeavesGuide.clearRepairState();
                set(SchematicWorldHandler.INSTANCE, SchematicWorldHandler.class, "world", oldWorld);
                Configs.Core.WORK_MODE.setOptionListValue(oldMode);
                Configs.Core.WORK_MODE_TYPE.setOptionListValue(oldFeature);
                Configs.Core.WORK_SWITCH.setBooleanValue(oldWork);
                Configs.Print.BREAK_WRONG_BLOCK.setBooleanValue(oldBlock);
                Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(oldState);
                Configs.Print.PRINT_SKIP_LIST.setStrings(oldFilters);
                Configs.Print.PRINT_SKIP.setBooleanValue(oldSkip);
                WaterFixture.bindTags(log, tags);
            }
        }
    }

    private static void exercise(WaterFixture f, Scenario scenario) throws Exception {
        var actions = f.runtime.interactionUtils();
        var natural = Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, false)
                .setValue(LeavesBlock.DISTANCE, 1);
        var persistent = natural.setValue(LeavesBlock.PERSISTENT, true);
        var log = Blocks.OAK_LOG.defaultBlockState();
        if (scenario == Scenario.REPLACING_ONLY_LOG || scenario == Scenario.SECOND_LOG_AT_SIX
                || scenario == Scenario.SECOND_LOG_AT_SEVEN || scenario == Scenario.SECOND_LOG_LOST) {
            // The neighboring leaf has distance one only because of the log being replaced.
            f.setCurrentState(POS, log);
            f.setCurrentState(NEIGHBOR, natural);
            f.setSchematicTarget(POS, natural.setValue(LeavesBlock.DISTANCE, 2));
            int range = scenario == Scenario.SECOND_LOG_AT_SEVEN ? 7 : 6;
            if (scenario != Scenario.REPLACING_ONLY_LOG) {
                for (int i = 1; i < range; i++) {
                    f.setCurrentState(POS.east(i), natural.setValue(LeavesBlock.DISTANCE, Math.min(i, range - i)));
                }
                f.setCurrentState(POS.east(range), log);
            }
            new Guides().buildAction(f.context(POS), pos -> true);
            assertEquals(scenario == Scenario.SECOND_LOG_AT_SIX || scenario == Scenario.SECOND_LOG_LOST,
                    actions.isBreakPending(POS));
            if (scenario == Scenario.SECOND_LOG_LOST) f.setCurrentState(POS.east(range), Blocks.AIR.defaultBlockState());
            actions.onTick();
            assertEquals(scenario == Scenario.SECOND_LOG_AT_SIX ? List.of(POS) : List.of(), f.mining.requests);
            return;
        }
        f.setCurrentState(POS, persistent);
        f.setSchematicTarget(POS, natural);
        f.setCurrentState(NEIGHBOR, log);
        f.setSchematicTarget(NEIGHBOR, log);
        new Guides().buildAction(f.context(POS), pos -> true);
        assertTrue(actions.isBreakPending(POS));
        if (scenario == Scenario.LOG_QUEUED_AFTER_LEAF) {
            actions.add(NEIGHBOR);
            assertTrue(actions.isBreakPending(NEIGHBOR));
        } else if (scenario == Scenario.SKIP_ENABLED) {
            Configs.Print.PRINT_SKIP_LIST.setStrings(List.of("minecraft:oak_leaves"));
            Configs.Print.PRINT_SKIP.setBooleanValue(true);
        } else if (scenario == Scenario.SCHEMATIC_REPLACED) {
            var replacement = f.allocate(WaterSupportRegressionTest.Schematic.class);
            replacement.states = Map.of(POS, persistent, NEIGHBOR, log);
            set(SchematicWorldHandler.INSTANCE, SchematicWorldHandler.class, "world", replacement);
        }
        // Exercise the dispatch guard even if the goal changes after the last scope refresh.
        actions.onTick();
        assertEquals(switch (scenario) {
            case STABLE_LOG -> List.of(POS);
            case LOG_QUEUED_AFTER_LEAF -> List.of(NEIGHBOR);
            default -> List.of();
        }, f.mining.requests);
    }
}
//#endif
