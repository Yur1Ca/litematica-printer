package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.InteractionUtils;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import fi.dy.masa.litematica.world.WorldSchematic;
import java.util.function.Predicate;
import java.util.function.Function;

/** Leaves have server-derived distance and a separate persistence flag. */
public final class LeavesGuide extends Guide {
    private static final LeafRepairTracker repairs = new LeafRepairTracker();
    private static ClientLevel repairLevel;
    private static WorldSchematic repairSchematic;
    private Predicate<BlockPos> repairAllowed = pos -> false;

    public LeavesGuide(SchematicBlockContext context) { super(context); }

    public void setRepairAllowed(Predicate<BlockPos> allowed) { this.repairAllowed = allowed; }

    public static void clearRepairState() {
        repairs.clear();
        repairLevel = null;
        repairSchematic = null;
    }

    public static void tickRepairs(ClientLevel level, WorldSchematic schematic) {
        if (repairLevel != level || repairSchematic != schematic) {
            clearRepairState();
            repairLevel = level;
            repairSchematic = schematic;
        }
        if (level != null) repairs.tick(level.getGameTime(), InteractionUtils.getRuntime()::isBreakPending);
    }

    public static void onServerBlockUpdate(ClientLevel level, BlockPos pos, BlockState state) {
        if (level != null && level == repairLevel) repairs.serverUpdate(pos, state, level.getGameTime());
    }

    private boolean sameScope() {
        return client.level == level && repairLevel == level && repairSchematic == schematic;
    }

    static int neighborDistance(Function<Direction, BlockState> neighbor) {
        int distance = 7;
        for (Direction side : Direction.values()) {
            BlockState state = neighbor.apply(side);
            //#if MC >= 260300
            //$$ if (state.is(BlockTags.PREVENTS_NEARBY_LEAF_DECAY)) return 1;
            //#else
            if (state.is(BlockTags.LOGS)) return 1;
            //#endif
            if (state.getBlock() instanceof LeavesBlock && state.hasProperty(LeavesBlock.DISTANCE)) {
                distance = Math.min(distance, state.getValue(LeavesBlock.DISTANCE) + 1);
            }
        }
        return distance;
    }

    static boolean persistenceMismatch(BlockState goal, BlockState actual) {
        return goal.getBlock() instanceof LeavesBlock && goal.getBlock() == actual.getBlock()
                && goal.getValue(LeavesBlock.PERSISTENT) != actual.getValue(LeavesBlock.PERSISTENT);
    }

    static boolean naturalReady(BlockState goal, int distance) {
        return goal.getBlock() instanceof LeavesBlock && !goal.getValue(LeavesBlock.PERSISTENT)
                && distance < 7 && distance == goal.getValue(LeavesBlock.DISTANCE);
    }

    static ItemStack naturalStack(BlockState goal) {
        ItemStack stack = new ItemStack(goal.getBlock().asItem());
        stack.set(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY
                .with(LeavesBlock.PERSISTENT, false));
        return stack;
    }

    static boolean matchesNaturalStack(ItemStack stack, BlockState goal) {
        if (!stack.is(goal.getBlock().asItem())) return false;
        var props = stack.get(DataComponents.BLOCK_STATE);
        // Only the persistence override is needed; distance must be recalculated by the world.
        return props != null && props.equals(BlockItemStateProperties.EMPTY.with(LeavesBlock.PERSISTENT, false));
    }

    static boolean matchesPersistentStack(ItemStack stack, BlockState goal) {
        if (!stack.is(goal.getBlock().asItem())) return false;
        var props = stack.get(DataComponents.BLOCK_STATE);
        return props == null || props.equals(BlockItemStateProperties.EMPTY)
                || props.equals(BlockItemStateProperties.EMPTY.with(LeavesBlock.PERSISTENT, true));
    }

    private boolean creative() {
        return client.player != null && client.player.getAbilities().instabuild;
    }

    private boolean readyForNatural() {
        for (Direction direction : Direction.values()) {
            BlockPos neighbor = blockPos.relative(direction);
            if (!level.hasChunk(neighbor.getX() >> 4, neighbor.getZ() >> 4)
                    || RuntimeAccess.get().hudStats().isPrintPlacementPending(neighbor)) return false;
        }
        return naturalReady(requiredState, neighborDistance(direction -> level.getBlockState(blockPos.relative(direction))));
    }

    @Override protected Result onBuildActionMissingBlock(BlockMatchResult state) {
        if (sameScope() && repairs.awaitsRemoval(blockPos, requiredState, level.getGameTime())) return Result.SKIP;
        if (!requiredState.getValue(LeavesBlock.PERSISTENT) && creative()
                && requiredState.getValue(LeavesBlock.DISTANCE) < 7) {
            // Build logs/inner leaves first; otherwise natural leaves can decay before the tree is ready.
            if (!readyForNatural()) return Result.SKIP;
            return Result.success(new Action().setItem(requiredBlock.asItem())
                    .setRequiredCreativeStack(naturalStack(requiredState))
                    .setRequiredStackPredicate(stack -> matchesNaturalStack(stack, requiredState)));
        }
        // A natural leaf stack configured by an earlier action must not accidentally
        // satisfy a later persistent-leaf request of the same item type.
        if (creative() && requiredState.getValue(LeavesBlock.PERSISTENT)
                && requiredState.getFluidState().isEmpty()) {
            return Result.success(new Action().setItem(requiredBlock.asItem())
                    .setRequiredCreativeStack(new ItemStack(requiredBlock.asItem()))
                    .setRequiredStackPredicate(stack -> matchesPersistentStack(stack, requiredState)));
        }
        // Survival cannot reproduce natural persistence through ordinary item placement.
        return Result.PASS;
    }

    @Override protected Result onBuildActionWrongState(BlockMatchResult state) {
        // Distance alone is not repaired by breaking leaves. The server updates it from neighbors.
        if (!persistenceMismatch(requiredState, currentState)) return Result.SKIP;
        // Respect the existing opt-in destructive repair setting. Do not remove wet leaves
        // or attempt a natural state that cannot survive or cannot be recreated in this mode.
        if (!creative() || !sameScope() || !repairAllowed.test(blockPos) || !Configs.Print.BREAK_WRONG_STATE_BLOCK.getBooleanValue()
                || !currentState.getFluidState().isEmpty() || !requiredState.getFluidState().isEmpty()
                || !requiredState.getValue(LeavesBlock.PERSISTENT) && !readyForNatural()
                || !InteractionUtils.canBreakBlock(blockPos) || !InteractionUtils.breakRestriction(currentState)) {
            return Result.SKIP;
        }
        // Validate the same goal and live leaf state again if the existing break queue is delayed.
        var runtime = InteractionUtils.getRuntime();
        repairs.request(blockPos, requiredState, level.getGameTime(), runtime.isBreakPending(blockPos),
                ticket -> runtime.add(blockPos, () -> sameScope()
                        && repairs.owns(ticket, level.getGameTime())
                        && ConfigUtils.isEnable() && ConfigUtils.isPrintMode()
                        && creative() && repairAllowed.test(blockPos)
                        && ConfigUtils.canInteracted(blockPos)
                        && Configs.Print.BREAK_WRONG_STATE_BLOCK.getBooleanValue()
                        && schematic.getBlockState(blockPos).equals(requiredState)
                        && level.getBlockState(blockPos).equals(currentState)
                        && (requiredState.getValue(LeavesBlock.PERSISTENT) || readyForNatural())
                        && InteractionUtils.canBreakBlock(blockPos) && InteractionUtils.breakRestriction(currentState),
                        () -> repairs.started(ticket, level.getGameTime())));
        return Result.SKIP;
    }
}
