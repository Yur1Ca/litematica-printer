package me.aleksilassila.litematica.printer.handler.handlers;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.handler.scan.ScanIntent;
import me.aleksilassila.litematica.printer.handler.scan.ScanWorkSlice;
import me.aleksilassila.litematica.printer.mixin_extension.BlockBreakResult;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.utils.InteractionUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/** Discovers trench boundaries and dispatches their breaks within the current scan budget. */
final class TrenchDiscovery {
    private static final Direction[] TRENCH_BOUNDARY_SIDES = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.DOWN
    };

    private TrenchDiscovery() {}

    static void refreshTrenchFillTargets(MineHandler mine) {
        if (!Configs.Mine.MINE_TRENCH_MODE.getBooleanValue()
                || mine.level() == null || mine.playerInteractionBox == null) {
            mine.trenchFill.clear();
            mine.scanEngine().resetOwner("trench");
            return;
        }
        PrinterBox interactionBox = mine.playerInteractionBox.get();
        if (interactionBox == null) return;
        ScanWorkSlice work = mine.scanEngine().openWorkSlice(MineHandler.NAME);
        long discoveryStart = mine.timing().start();
        try {
            if (work.isExceeded(0L)) return;
            List<PrinterBox> sourceBoxes = mine.scanSources(interactionBox);
            mine.trenchFill.refreshScope(sourceBoxes, mine.level().getGameTime(),
                    pos -> mine.isFluid(mine.level().getBlockState(pos)),
                    pos -> isTrenchBreakTarget(mine, pos, mine.level().getBlockState(pos)));
            Predicate<BlockPos> protectedTarget = pos -> pos.equals(mine.activeMinePos);
            long now = mine.level().getGameTime();
            int remaining = mine.trenchFill.discoveryAllowance(now, mine::canReachTrenchTarget, protectedTarget);
            if (remaining == 0 || work.isExceeded(0L)) return;
            Set<BlockPos> discovered = new LinkedHashSet<>();
            Set<BlockPos> breakTargets = new LinkedHashSet<>();
            Iterable<BlockPos> source = mine.scanEngine().iterable("trench", trenchSourceBoxes(sourceBoxes),
                    mine.level(), null, mine.player(), 0, ScanIntent.TRENCH, pos -> {
                        BlockState state = mine.level().getBlockState(pos);
                        if (mine.isFluid(state)) discovered.add(pos.immutable());
                        else if (isTrenchBreakTarget(mine, pos, state)) breakTargets.add(pos.immutable());
                        else return false;
                        return true;
                    }, pos -> !mine.trenchFill.retains(pos));
            var iterator = source.iterator();
            // Check capacity before hasNext(), which may advance the persistent source.
            while (discovered.size() + breakTargets.size() < remaining && !work.isExceeded(0L)
                    && iterator.hasNext()) iterator.next();
            mine.trenchFill.retainBatch(discovered, breakTargets, now, mine::canReachTrenchTarget, protectedTarget);
        } finally {
            work.finish(0L);
            mine.timing().finish(MineHandler.NAME,
                    me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Stage.TRENCH_DISCOVERY,
                    discoveryStart);
        }
    }

    static boolean canBreakTrenchTarget(MineHandler mine, BlockPos pos) {
        if (mine.level() == null || !MineToolDispatch.canInspectMineTarget(mine, pos)) return false;
        BlockState state = mine.level().getBlockState(pos);
        return isTrenchBreakTarget(mine, pos, state) && InteractionUtils.canBreakBlock(pos) && mine.mineRestriction(state);
    }

    static void executeTrenchBreak(MineHandler mine, BlockPos pos, AtomicReference<Boolean> skipIteration) {
        if (mine.level() == null || !isWithinTrenchScope(mine, pos)
                || !isTrenchBreakTarget(mine, pos, mine.level().getBlockState(pos))) {
            mine.trenchFill.removeBreakTarget(pos);
            return;
        }
        if (!mine.canReachTrenchTarget(pos)) {
            skipIteration.set(true);
            return;
        }
        if (!mine.trenchFill.canAttempt(pos, mine.level().getGameTime())) {
            mine.consumeExecution(false);
            return;
        }
        if (!canBreakTrenchTarget(mine, pos)) {
            mine.consumeExecution(false);
            return;
        }
        if (!mine.toolSession.hasInstantBudget() || mine.activeMinePos != null && !mine.activeMinePos.equals(pos)) {
            mine.consumeExecution(false);
            skipIteration.set(true);
            return;
        }
        BlockBreakResult result = InteractionUtils.getRuntime()
                .continueDestroyBlockForMine(pos, Direction.DOWN, true);
        MineToolDispatch.accountMineDispatch(mine, result);
        MineResultReporter.record(pos, result);
        if (result == BlockBreakResult.IN_PROGRESS) {
            MineToolDispatch.setActiveMineTarget(mine, pos.immutable());
        } else if (result == BlockBreakResult.BLOCKED) {
            mine.trenchFill.deferForInventory(pos, mine.level().getGameTime() + 20L);
            mine.consumeExecution(false);
            return;
        } else {
            mine.trenchFill.removeBreakTarget(pos);
        }
        skipIteration.set(mine.toolSession.shouldStop(result, mine.activeMinePos != null));
    }

    private static List<PrinterBox> trenchSourceBoxes(List<PrinterBox> boxes) {
        List<PrinterBox> result = new ArrayList<>(boxes.size() * 6);
        for (PrinterBox box : boxes) {
            result.add(box);
            result.add(new PrinterBox(box.minX - 1, box.minY, box.minZ, box.minX - 1, box.maxY, box.maxZ));
            result.add(new PrinterBox(box.maxX + 1, box.minY, box.minZ, box.maxX + 1, box.maxY, box.maxZ));
            result.add(new PrinterBox(box.minX, box.minY, box.minZ - 1, box.maxX, box.maxY, box.minZ - 1));
            result.add(new PrinterBox(box.minX, box.minY, box.maxZ + 1, box.maxX, box.maxY, box.maxZ + 1));
            result.add(new PrinterBox(box.minX, box.minY - 1, box.minZ, box.maxX, box.minY - 1, box.maxZ));
        }
        return result;
    }

    static boolean isWithinTrenchScope(MineHandler mine, BlockPos pos) {
        if (mine.playerInteractionBox == null || mine.playerInteractionBox.get() == null) return false;
        for (PrinterBox box : mine.scanSources(mine.playerInteractionBox.get())) {
            if (box.contains(pos)) return true;
            for (Direction side : TRENCH_BOUNDARY_SIDES) {
                if (box.contains(pos.relative(side.getOpposite()))) return true;
            }
        }
        return false;
    }

    static boolean isTrenchBreakTarget(MineHandler mine, BlockPos pos, BlockState state) {
        if (state == null || state.getBlock() instanceof LiquidBlock) return false;
        return !state.getFluidState().isEmpty()
                || (state.is(Blocks.BUDDING_AMETHYST) && !mine.inSelection(pos));
    }
}
