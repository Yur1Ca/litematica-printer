package me.aleksilassila.litematica.printer.enums;

import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.utils.minecraft.BlockStateUtils;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ComposterBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;

public enum BlockMatchResult {
    /**
     * 缺失方块：实际位置为空，或当前方块在可替换列表中且启用了替换功能
     */
    MISSING,

    /**
     * 方块错误：方块类型完全不同，且不满足缺失/状态错误的条件
     */
    WRONG_BLOCK,

    /**
     * 状态错误：方块类型相同，但方块状态（如朝向、亮度等）不一致
     */
    WRONG_STATE,

    /**
     * 正确匹配：原理图方块与实际方块的类型和状态完全一致
     */
    CORRECT;


    /** Compare placement settings while allowing automatic world transitions. */
    public static boolean matchesPlacement(BlockState required, BlockState actual) {
        if (required.equals(actual)) return true;
        // The first item plants a shoot. Stacking or natural growth changes its form and foliage.
        if (BlockStateUtils.isBambooPlant(required)) return BlockStateUtils.isBambooPlant(actual);
        if (!required.is(actual.getBlock())) return false;
        if (required.is(Blocks.COMPOSTER)) {
            // A full composter always matures from level seven to eight.
            return required.getValue(ComposterBlock.LEVEL) == 7 && actual.getValue(ComposterBlock.LEVEL) == 8;
        }
        if (required.is(Blocks.REPEATER)) {
            return required.setValue(BlockStateProperties.POWERED, actual.getValue(BlockStateProperties.POWERED))
                    .setValue(BlockStateProperties.LOCKED, actual.getValue(BlockStateProperties.LOCKED)).equals(actual);
        }
        if (required.is(Blocks.COMPARATOR)) {
            return required.setValue(BlockStateProperties.POWERED, actual.getValue(BlockStateProperties.POWERED)).equals(actual);
        }
        return (required.is(Blocks.REDSTONE_LAMP) || required.is(Blocks.REDSTONE_TORCH)
                || required.is(Blocks.REDSTONE_WALL_TORCH))
                && required.setValue(BlockStateProperties.LIT, actual.getValue(BlockStateProperties.LIT)).equals(actual);
    }

    /** Wire strength can change between a print click and its receipt without changing the connections. */
    public static boolean matchesPlacementConfirmation(BlockState expected, BlockState observed) {
        if (expected.is(Blocks.REDSTONE_WIRE) && observed.is(Blocks.REDSTONE_WIRE)) {
            return expected.setValue(BlockStateProperties.POWER, observed.getValue(BlockStateProperties.POWER)).equals(observed);
        }
        return matchesPlacement(expected, observed);
    }

    public static BlockMatchResult compare(SchematicBlockContext context, Property<?>... propertiesToIgnore) {
        if (matchesPlacement(context.requiredState, context.currentState)) {
            return CORRECT;
        }
        if (context.requiredState.getBlock().equals(context.currentState.getBlock())) {
            if (BlockStateUtils.statesEqualIgnoreProperties(context.requiredState, context.currentState, propertiesToIgnore)) {
                return CORRECT;
            }
            return WRONG_STATE;
        }
        if (!context.requiredState.isAir() && BlockStateUtils.isReplaceable(context.currentState)) {
            if (context.currentState.getBlock() instanceof SnowLayerBlock
                    && context.currentState.getValue(SnowLayerBlock.LAYERS) > 1) return WRONG_BLOCK;
            return MISSING;
        }
        return WRONG_BLOCK;
    }
}

