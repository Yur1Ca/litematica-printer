package me.aleksilassila.litematica.printer.feature.print;

import me.aleksilassila.litematica.printer.utils.FilterUtils;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ColoredFallingBlock;
import net.minecraft.world.level.block.ConcretePowderBlock;
import net.minecraft.world.level.block.CryingObsidianBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SandBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.TransparentBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/** Eligibility before building print workflows; it neither starts nor advances an interaction. */
public final class PrintPlanner {
    private PrintPlanner() {}

    public static boolean canInspect(boolean placementPending, boolean recentlyBroken, boolean activeWorkflow) {
        return !placementPending && (!recentlyBroken || activeWorkflow);
    }

    /** Unrecognised blocks retain their construction order, including devices with neighbour updates. */
    public static @Nullable Item batchMaterial(BlockState current, BlockState required, boolean stableFloor) {
        if (current.isAir()) return batchMaterial(required, stableFloor);
        // A scan can deliver an ordinary position after its placement was already confirmed.
        // AIR means no work. Unknown blocks and actual replacements still preserve construction order.
        return current.equals(required) && batchMaterial(required, true) != null
                ? net.minecraft.world.item.Items.AIR : null;
    }

    public static @Nullable Item batchMaterial(BlockState state, boolean stableFloor) {
        var type = state.getBlock().getClass();
        if (type == Block.class || type == StainedGlassBlock.class || type == TransparentBlock.class || type == CryingObsidianBlock.class
                || type == RotatedPillarBlock.class
                || type == SlabBlock.class && state.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.BOTTOM
                && !state.getValue(BlockStateProperties.WATERLOGGED)) return state.getBlock().asItem();
        if (type == ConcretePowderBlock.class || type == SandBlock.class || type == ColoredFallingBlock.class) {
            if (stableFloor) return state.getBlock().asItem();
        }
        return null;
    }

    public static boolean skipRequiredState(BlockState required, boolean skipEnabled, String[] filters) {
        if (!skipEnabled) return false;
        for (String filter : filters) {
            if (FilterUtils.matchName(filter, required)) return true;
        }
        return false;
    }
}
