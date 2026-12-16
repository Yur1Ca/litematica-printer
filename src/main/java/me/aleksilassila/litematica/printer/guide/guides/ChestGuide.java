package me.aleksilassila.litematica.printer.guide.guides;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import me.aleksilassila.litematica.printer.guide.Guide;
import me.aleksilassila.litematica.printer.guide.Result;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import me.aleksilassila.litematica.printer.printer.action.Action;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;

/**
 * 箱子
 */
public class ChestGuide extends Guide {

    public ChestGuide(SchematicBlockContext context) {
        super(context);
    }

    @Override
    protected Result onBuildActionMissingBlock(BlockMatchResult state) {
        Direction facing = getProperty(requiredState, ChestBlock.FACING).orElseThrow();

        Direction facingOpposite = facing.getOpposite();
        ChestType chestType = getProperty(requiredState, BlockStateProperties.CHEST_TYPE).orElse(ChestType.SINGLE);

        if (chestType == ChestType.SINGLE) {
            var noChestSides = unpairedSides(blockPos);
            // 有水平方向的箱子邻居 → 潜行放置（防止自动合并）
            boolean hasChestNeighbor = Direction.Plane.HORIZONTAL.stream()
                    .anyMatch(s -> !noChestSides.containsKey(s));
            if (hasChestNeighbor) {
                return Result.success(new Action().setSides(noChestSides).setLookDirection(facingOpposite).setShift());
            }
            return Result.success(new Action().setSides(noChestSides).setLookDirection(facingOpposite));
        }

        Direction partnerDir = chestType == ChestType.LEFT
                ? facing.getClockWise()
                : facing.getCounterClockWise();
        BlockPos partnerPos = blockPos.relative(partnerDir);
        BlockState expectedPartner = schematic.getBlockState(partnerPos);
        BlockState actualPartner = level.getBlockState(partnerPos);
        DoubleChestStep step = chooseDoubleChestStep(requiredState, expectedPartner, actualPartner,
                blockPos, partnerPos);
        if (step == DoubleChestStep.JOIN_PARTNER) {
            // Click the matching partner, which may already have its half set by the placement protocol.
            return Result.success(new Action().setSides(partnerDir).setRequiresSupport()
                    .setLookDirection(facingOpposite).setShift());
        }
        if (step == DoubleChestStep.WAIT) {
            // 两格都空，且原先优先的一侧没有可用支撑时，才改由另一侧起放。
            if (Configs.Print.PLACE_IN_AIR.getBooleanValue() || !currentState.isAir() || !actualPartner.isAir()
                    || !isMatchingPartner(requiredState, expectedPartner)
                    || new Action().setSides(unpairedSides(partnerPos)).getValidSide(level, partnerPos) != null) {
                return Result.SKIP;
            }
        }
        Action first = new Action().setSides(unpairedSides(blockPos)).setLookDirection(facingOpposite).setShift();
        if (step == DoubleChestStep.WAIT && first.getValidSide(level, blockPos) == null) return Result.SKIP;
        return Result.success(first);
    }

    private Map<Direction, Vec3> unpairedSides(BlockPos pos) {
        Map<Direction, Vec3> sides = new HashMap<>();
        for (Direction side : Direction.values()) {
            if (side.getAxis().isHorizontal()
                    && level.getBlockState(pos.relative(side)).getBlock() instanceof ChestBlock) continue;
            sides.put(side, Vec3.ZERO);
        }
        return sides;
    }

    private static boolean isMatchingPartner(BlockState required, BlockState partner) {
        return partner.getBlock() instanceof ChestBlock && partner.getBlock() == required.getBlock()
                && partner.getValue(ChestBlock.FACING) == required.getValue(ChestBlock.FACING)
                && partner.getValue(ChestBlock.TYPE) == (required.getValue(ChestBlock.TYPE) == ChestType.LEFT
                        ? ChestType.RIGHT : ChestType.LEFT);
    }

    static DoubleChestStep chooseDoubleChestStep(BlockState required, BlockState expectedPartner,
                                                 BlockState actualPartner,
                                                 BlockPos targetPos,
                                                 BlockPos partnerPos) {
        if (!isMatchingPartner(required, expectedPartner)) return DoubleChestStep.WAIT;
        if (actualPartner.getBlock() != required.getBlock()) {
            return targetPos.getX() < partnerPos.getX() || targetPos.getZ() < partnerPos.getZ()
                    ? DoubleChestStep.FIRST_HALF : DoubleChestStep.WAIT;
        }
        ChestType actualPartnerType = actualPartner.getValue(BlockStateProperties.CHEST_TYPE);
        return actualPartner.getValue(ChestBlock.FACING) == required.getValue(ChestBlock.FACING)
                && (actualPartnerType == ChestType.SINGLE
                    || actualPartnerType == expectedPartner.getValue(BlockStateProperties.CHEST_TYPE))
                ? DoubleChestStep.JOIN_PARTNER : DoubleChestStep.WAIT;
    }

    enum DoubleChestStep { FIRST_HALF, JOIN_PARTNER, WAIT }

    @Override
    protected Result onBuildActionWrongState(BlockMatchResult state) {
        return Result.SKIP;
    }
}
