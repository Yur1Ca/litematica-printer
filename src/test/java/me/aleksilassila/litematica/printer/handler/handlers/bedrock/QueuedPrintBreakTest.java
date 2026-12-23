//#if MC == 260100 || MC == 260300
package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import fi.dy.masa.litematica.world.SchematicWorldHandler;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.PrintModeType;
import me.aleksilassila.litematica.printer.enums.WorkingModeType;
import me.aleksilassila.litematica.printer.guide.Guides;
import me.aleksilassila.litematica.printer.handler.handlers.bedrock.WaterSupportRegressionTest.WaterFixture;
import me.aleksilassila.litematica.printer.mixin_extension.BlockBreakResult;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.ActionBroker;
import me.aleksilassila.litematica.printer.runtime.PrinterRuntime;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockPlacementRegressionTest.get;
import static me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockPlacementRegressionTest.set;
import static org.junit.jupiter.api.Assertions.*;

class QueuedPrintBreakTest {
    private static final BlockPos POS = new BlockPos(0, 64, 0);

    enum Scenario {
        UNCHANGED, CORRECTED, OTHER_REPLACEMENT, NEW_GOAL, SCHEMATIC_REPLACED, DISABLED,
        EXTRA, EXTRA_DISABLED, STATE, STATE_CORRECTED, STATE_DISABLED, SKIPPED, IN_PROGRESS,
        SCOPE_CHANGED, SKIP_WATERLOGGED, STALE_FIRST, FILTER_DISABLED, FILTER_MISS
    }

    @BeforeAll static void bootstrap() { BedrockPlacementRegressionTest.bootstrap(); }

    @ParameterizedTest
    @EnumSource(Scenario.class)
    void recheckBeforeEachMiningRequest(Scenario scenario) throws Exception {
        try (var f = new WaterFixture()) {
            var oldWorld = get(SchematicWorldHandler.INSTANCE, SchematicWorldHandler.class, "world");
            var oldMode = Configs.Core.WORK_MODE.getOptionListValue();
            var oldType = Configs.Core.WORK_MODE_TYPE.getOptionListValue();
            var toggles = List.of(Configs.Core.WORK_SWITCH, Configs.Print.BREAK_WRONG_BLOCK,
                    Configs.Print.BREAK_WRONG_STATE_BLOCK, Configs.Print.BREAK_EXTRA_BLOCK, Configs.Print.PRINT_SKIP);
            var oldValues = toggles.stream().map(toggle -> toggle.getBooleanValue()).toList();
            var oldFilters = List.copyOf(Configs.Print.PRINT_SKIP_LIST.getStrings());
            try {
                set(SchematicWorldHandler.INSTANCE, SchematicWorldHandler.class, "world", f.schematic);
                Configs.Core.WORK_MODE.setOptionListValue(WorkingModeType.SINGLE);
                Configs.Core.WORK_MODE_TYPE.setOptionListValue(PrintModeType.PRINTER);
                toggles.forEach(toggle -> toggle.setBooleanValue(true));
                Configs.Print.PRINT_SKIP.setBooleanValue(false);
                var player = f.client.player;
                player.containerMenu = new InventoryMenu(player.getInventory(), true, player);
                set(player, Entity.class, "position", new Vec3(0.5, 64, 0.5));
                set(player, Entity.class, "eyeHeight", 1.5F);
                set(f.runtime, PrinterRuntime.class, "actionBroker", new ActionBroker(f.runtime, null));
                exercise(f, scenario);
            } finally {
                set(SchematicWorldHandler.INSTANCE, SchematicWorldHandler.class, "world", oldWorld);
                Configs.Core.WORK_MODE.setOptionListValue(oldMode);
                Configs.Core.WORK_MODE_TYPE.setOptionListValue(oldType);
                Configs.Print.PRINT_SKIP_LIST.setStrings(oldFilters);
                for (int i = 0; i < toggles.size(); i++) toggles.get(i).setBooleanValue(oldValues.get(i));
            }
        }
    }

    private static void exercise(WaterFixture f, Scenario scenario) throws Exception {
        var actions = f.runtime.interactionUtils();
        boolean extra = scenario == Scenario.EXTRA || scenario == Scenario.EXTRA_DISABLED;
        boolean state = scenario == Scenario.STATE || scenario == Scenario.STATE_CORRECTED || scenario == Scenario.STATE_DISABLED;
        var goal = (extra ? Blocks.AIR : state ? Blocks.FURNACE : Blocks.STONE).defaultBlockState();
        if (scenario == Scenario.SKIP_WATERLOGGED) goal = f.required;
        f.setCurrentState(POS, state ? goal.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.SOUTH)
                : Blocks.DIRT.defaultBlockState());
        f.setSchematicTarget(POS, goal);
        var allowed = new AtomicBoolean(true);
        var context = new SchematicBlockContext(f.client, f.level, f.schematic, POS, pos -> allowed.get());
        new Guides().buildAction(context, context.repairAllowed);
        assertTrue(actions.isBreakPending(POS), "The original target requires a break");

        switch (scenario) {
            case CORRECTED, STATE_CORRECTED -> f.setCurrentState(POS, goal);
            case OTHER_REPLACEMENT -> f.setCurrentState(POS, Blocks.CHEST.defaultBlockState());
            case NEW_GOAL -> f.setSchematicTarget(POS, Blocks.DIRT.defaultBlockState());
            case SCHEMATIC_REPLACED -> {
                var replacement = f.allocate(WaterSupportRegressionTest.Schematic.class);
                replacement.states = java.util.Map.of(POS, goal);
                set(SchematicWorldHandler.INSTANCE, SchematicWorldHandler.class, "world", replacement);
            }
            case SCOPE_CHANGED -> allowed.set(false);
            case SKIP_WATERLOGGED -> Configs.Print.SKIP_WATERLOGGED_BLOCK.setBooleanValue(true);
            case STALE_FIRST -> {
                var next = POS.east();
                f.setCurrentState(next, Blocks.DIRT.defaultBlockState());
                f.setSchematicTarget(next, goal);
                new Guides().buildAction(f.context(next), pos -> true);
                f.setCurrentState(POS, goal);
                actions.onTick();
                assertEquals(List.of(next), f.mining.requests);
                assertFalse(actions.isBreakPending(POS));
                return;
            }
            case DISABLED -> Configs.Print.BREAK_WRONG_BLOCK.setBooleanValue(false);
            case EXTRA_DISABLED -> Configs.Print.BREAK_EXTRA_BLOCK.setBooleanValue(false);
            case STATE_DISABLED -> Configs.Print.BREAK_WRONG_STATE_BLOCK.setBooleanValue(false);
            case SKIPPED, FILTER_DISABLED, FILTER_MISS -> {
                Configs.Print.PRINT_SKIP_LIST.setStrings(List.of(
                        scenario == Scenario.FILTER_MISS ? "minecraft:glass" : "minecraft:stone"));
                Configs.Print.PRINT_SKIP.setBooleanValue(scenario != Scenario.FILTER_DISABLED);
            }
            case IN_PROGRESS -> {
                var mining = f.allocate(ProgressMining.class);
                mining.requests = new ArrayList<>();
                f.client.gameMode = mining;
                actions.onTick();
                assertEquals(List.of(POS), mining.requests);
                assertTrue(actions.isActiveDestroyTarget(POS));
                f.setCurrentState(POS, goal);
                actions.onTick();
                assertEquals(List.of(POS), mining.requests, "Do not continue mining a replacement");
                assertFalse(actions.isBreakPending(POS));
                return;
            }
        }
        actions.onTick();
        boolean expected = scenario == Scenario.UNCHANGED || scenario == Scenario.EXTRA || scenario == Scenario.STATE
                || scenario == Scenario.FILTER_DISABLED || scenario == Scenario.FILTER_MISS;
        assertEquals(expected ? List.of(POS) : List.of(), f.mining.requests);
        assertEquals(expected, actions.isBreakPending(POS), "Only dispatched breaks should wait for confirmation");
    }

    static class ProgressMining extends WaterSupportRegressionTest.WaterGameMode {
        @Override public BlockBreakResult litematica_printer$continueDestroyBlock(boolean prediction, BlockPos pos,
                Direction direction, boolean delayed, boolean switchTool) {
            requests.add(pos.immutable());
            return BlockBreakResult.IN_PROGRESS;
        }
    }
}
//#endif
