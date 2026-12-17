package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.feature.print.PrintPlanner;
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
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.BlockState;
import fi.dy.masa.litematica.world.WorldSchematic;
import fi.dy.masa.litematica.world.SchematicWorldHandler;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.function.Predicate;
import java.util.function.Function;

/** Leaves have server-derived distance and a separate persistence flag. */
public final class LeavesGuide extends Guide {
    private static final LeafRepairTracker repairs = new LeafRepairTracker();
    private Predicate<BlockPos> repairAllowed = pos -> false;

    public LeavesGuide(SchematicBlockContext context) { super(context); }

    public void setRepairAllowed(Predicate<BlockPos> allowed) { this.repairAllowed = allowed; }

    public static void clearRepairState() {
        repairs.clear();
    }

    public static void tickRepairs(ClientLevel level, WorldSchematic schematic) {
        repairs.switchScope(level, schematic);
        if (level != null) repairs.tick(level.getGameTime(), InteractionUtils.getRuntime()::isBreakPending);
    }

    public static void onServerBlockUpdate(ClientLevel level, BlockPos pos, BlockState state) {
        if (level != null && repairs.inLevel(level)) repairs.serverUpdate(pos, state, level.getGameTime());
    }

    private boolean sameScope() {
        return client.level == level && repairs.inScope(level, schematic);
    }

    private static boolean supportsLeaves(BlockState state) {
        //#if MC >= 260100
        return state.is(BlockTags.PREVENTS_NEARBY_LEAF_DECAY);
        //#else
        //$$ return state.is(BlockTags.LOGS);
        //#endif
    }

    static int neighborDistance(Function<Direction, BlockState> neighbor) {
        int distance = 7;
        for (Direction side : Direction.values()) {
            BlockState state = neighbor.apply(side);
            if (supportsLeaves(state)) return 1;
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
                && distance >= 1 && distance < 7;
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

    private static boolean creativeNatural(SchematicBlockContext context) {
        var goal = context.requiredState;
        return goal.getBlock() instanceof LeavesBlock && !goal.getValue(LeavesBlock.PERSISTENT)
                && context.client.player != null && context.client.player.getAbilities().instabuild;
    }

    /** A bucket can fill an existing leaf without removing it. Ice still needs a safe replacement. */
    public static boolean deferNaturalPlacement(SchematicBlockContext context, boolean waterTask) {
        if (!creativeNatural(context)) return false;
        boolean wet = context.requiredState.getValue(BlockStateProperties.WATERLOGGED);
        boolean ice = waterTask && wet && Configs.Print.PRINT_ICE_FOR_WATER.getBooleanValue();
        if (!wet && context.currentState.isAir()) return false; // Checked once by the missing-block guide.
        // Persistence repairs have their own guard. Only ice can remove an existing dry leaf here.
        if (context.currentState.is(context.requiredState.getBlock())
                && (!ice || context.currentState.getValue(BlockStateProperties.WATERLOGGED))) return false;
        return !new LeavesGuide(context).readyForNatural(ice);
    }

    /** Both the water and default guides would otherwise enqueue an unconditional wrong-block break. */
    public static boolean handleNaturalReplacement(SchematicBlockContext context, Predicate<BlockPos> allowed) {
        if (!creativeNatural(context)) return false;
        var guide = new LeavesGuide(context);
        guide.setRepairAllowed(allowed);
        if (guide.canReplace()) {
            InteractionUtils.getRuntime().add(guide.blockPos, guide::canReplace, () -> {});
        }
        return true;
    }

    private boolean canReplace() {
        return Configs.Print.BREAK_WRONG_BLOCK.getBooleanValue()
                && !(Configs.Print.SKIP_WATERLOGGED_BLOCK.getBooleanValue()
                    && requiredState.getValue(BlockStateProperties.WATERLOGGED))
                && readyForNatural(true) && canStillRemove();
    }

    private boolean canStillRemove() {
        if (Configs.Print.PRINT_SKIP.getBooleanValue() && PrintPlanner.skipRequiredState(
                requiredState, true, Configs.Print.PRINT_SKIP_LIST.getStrings().toArray(String[]::new))) return false;
        return client.level == level && SchematicWorldHandler.getSchematicWorld() == schematic
                && ConfigUtils.isEnable() && ConfigUtils.isPrintMode() && creative()
                && repairAllowed.test(blockPos) && ConfigUtils.canInteracted(blockPos)
                && schematic.getBlockState(blockPos).equals(requiredState)
                && level.getBlockState(blockPos).equals(currentState)
                && InteractionUtils.canBreakBlock(blockPos) && InteractionUtils.breakRestriction(currentState);
    }

    private boolean readyForNatural(boolean removing) {
        var runtime = RuntimeAccess.get();
        for (Direction direction : Direction.values()) {
            BlockPos neighbor = blockPos.relative(direction);
            if (!level.hasChunk(neighbor.getX() >> 4, neighbor.getZ() >> 4)
                    || runtime.hudStats().isPrintPlacementPending(neighbor)) return false;
        }
        int distance = neighborDistance(direction -> {
            BlockPos pos = blockPos.relative(direction);
            return runtime.interactionUtils().isBreakPending(pos) ? Blocks.AIR.defaultBlockState()
                    : level.getBlockState(pos);
        });
        if (!naturalReady(requiredState, distance)) return false;
        return !removing || distance == 1 || currentState.isAir() || currentState.canBeReplaced()
                || hasIndependentSupport();
    }

    // Only before removal. A nearby leaf can owe its distance to the very log we would break.
    private boolean hasIndependentSupport() {
        var runtime = RuntimeAccess.get();
        var seen = new HashSet<BlockPos>();
        var frontier = new ArrayDeque<BlockPos>();
        seen.add(blockPos);
        frontier.add(blockPos);
        for (int step = 1; step <= 6 && !frontier.isEmpty(); step++) {
            for (int n = frontier.size(); n > 0; n--) {
                BlockPos from = frontier.removeFirst();
                for (Direction side : Direction.values()) {
                    BlockPos next = from.relative(side);
                    if (!seen.add(next) || !level.hasChunk(next.getX() >> 4, next.getZ() >> 4)) continue;
                    var state = level.getBlockState(next);
                    boolean support = supportsLeaves(state);
                    if (!support && !(state.getBlock() instanceof LeavesBlock)) continue;
                    if (runtime.hudStats().isPrintPlacementPending(next)
                            || runtime.interactionUtils().isBreakPending(next)) continue;
                    if (support) return true;
                    if (step < 6) frontier.addLast(next);
                }
            }
        }
        return false;
    }

    @Override protected Result onBuildActionMissingBlock(BlockMatchResult state) {
        if (sameScope() && repairs.awaitsRemoval(blockPos, requiredState, level.getGameTime())) return Result.SKIP;
        if (!requiredState.getValue(LeavesBlock.PERSISTENT)) {
            // Survival uses the ordinary leaf item even though vanilla makes it persistent.
            if (!creative()) return Result.PASS;
            // Build logs/inner leaves first; otherwise natural leaves can decay before the tree is ready.
            if (!readyForNatural(false)) return Result.SKIP;
            return Result.success(new Action().setItem(requiredBlock.asItem())
                    .setRequiredCreativeStack(naturalStack(requiredState))
                    .setRequiredStackPredicate(stack -> matchesNaturalStack(stack, requiredState)));
        }
        // A natural leaf stack configured by an earlier action must not accidentally
        // satisfy a later persistent-leaf request of the same item type.
        if (creative() && requiredState.getValue(LeavesBlock.PERSISTENT)) {
            return Result.success(new Action().setItem(requiredBlock.asItem())
                    .setRequiredCreativeStack(new ItemStack(requiredBlock.asItem()))
                    .setRequiredStackPredicate(stack -> matchesPersistentStack(stack, requiredState)));
        }
        return Result.PASS;
    }

    @Override protected Result onBuildActionWrongState(BlockMatchResult state) {
        // Distance alone is not repaired by breaking leaves. The server updates it from neighbors.
        if (!persistenceMismatch(requiredState, currentState)) return Result.SKIP;
        // Respect the existing opt-in destructive repair setting. Do not remove wet leaves
        // or attempt a natural state that cannot survive or cannot be recreated in this mode.
        if (!creative() || !sameScope() || !repairAllowed.test(blockPos) || !Configs.Print.BREAK_WRONG_STATE_BLOCK.getBooleanValue()
                || !currentState.getFluidState().isEmpty() || !requiredState.getFluidState().isEmpty()
                || !requiredState.getValue(LeavesBlock.PERSISTENT) && !readyForNatural(true)
                || !InteractionUtils.canBreakBlock(blockPos) || !InteractionUtils.breakRestriction(currentState)) {
            return Result.SKIP;
        }
        // Validate the same goal and live leaf state again if the existing break queue is delayed.
        var runtime = InteractionUtils.getRuntime();
        repairs.request(blockPos, requiredState, level.getGameTime(), runtime.isBreakPending(blockPos),
                ticket -> runtime.add(blockPos, () -> sameScope()
                        && repairs.owns(ticket, level.getGameTime())
                        && Configs.Print.BREAK_WRONG_STATE_BLOCK.getBooleanValue()
                        && canStillRemove()
                        && (requiredState.getValue(LeavesBlock.PERSISTENT) || readyForNatural(true)),
                        () -> repairs.started(ticket, level.getGameTime())));
        return Result.SKIP;
    }
}
