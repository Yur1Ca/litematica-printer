package me.aleksilassila.litematica.printer.handler.handlers;

import me.aleksilassila.litematica.printer.feature.SharedPlacementSettings;
import me.aleksilassila.litematica.printer.feature.fill.FillPlanner;
import me.aleksilassila.litematica.printer.interfaces.Implementation;
import me.aleksilassila.litematica.printer.printer.PlayerLook;
import me.aleksilassila.litematica.printer.printer.PrinterUtils;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.BlockUtils;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/** Resolves a click in the target cell. Only a rejected material invalidates the current item choice. */
record FillPlacement(BlockPos target, Direction face, PlayerLook look, boolean shift, Item item, BlockItem rejectedItem) {
    static FillPlacement resolve(ClientLevel level, LocalPlayer player, SharedPlacementSettings settings,
                                 BlockPos blockPos, BlockState currentState, Direction playerDirection) {
        if (level == null || player == null || blockPos == null) return null;
        Direction side = placementSide(level, blockPos, settings, playerDirection);
        if (side == null) return null;
        boolean placeInAir = settings.placeInAir();
        BlockPos clickTarget = placeInAir ? blockPos : blockPos.relative(side);
        Direction clickSide = side.getOpposite();
        ItemStack material = player.getMainHandItem();
        BlockState clickedState = placeInAir ? currentState : level.getBlockState(clickTarget);
        boolean useShift = Implementation.isInteractive(clickedState.getBlock());
        PlayerLook look = new PlayerLook(clickSide);
        if (material.getItem() instanceof BlockItem blockItem
                && !(placeInAir && currentState.isAir() && blockItem.getClass() == BlockItem.class)
                && PrinterUtils.placementInTargetCell(level, player, blockPos, clickTarget, clickSide,
                        material, blockItem, look, useShift) == null) {
            // An automatic click can use another support face, or another face of a stackable target.
            Direction alternate = ConfigUtils.getFillModeFacing() == null
                    && (!placeInAir || currentState.is(blockItem.getBlock()))
                    ? alternateSide(level, player, blockPos, side, material, blockItem, placeInAir) : null;
            if (alternate == null) return new FillPlacement(clickTarget, clickSide, look, useShift, blockItem, blockItem);
            clickTarget = placeInAir ? blockPos : blockPos.relative(alternate);
            clickSide = alternate.getOpposite();
            look = new PlayerLook(clickSide);
            useShift = Implementation.isInteractive(level.getBlockState(clickTarget).getBlock());
        }
        return new FillPlacement(clickTarget, clickSide, look, useShift, material.getItem(), null);
    }

    private static Direction alternateSide(ClientLevel level, LocalPlayer player, BlockPos target, Direction rejected, ItemStack material,
                                           BlockItem blockItem, boolean placeInAir) {
        return FillPlanner.placementSide(false, null, null, side -> {
            if (side == rejected || (!placeInAir && !isValidSide(level, target, side))) return false;
            BlockPos clicked = placeInAir ? target : target.relative(side);
            Direction face = side.getOpposite();
            boolean useShift = Implementation.isInteractive(level.getBlockState(clicked).getBlock());
            return PrinterUtils.placementInTargetCell(level, player, target, clicked, face, material, blockItem,
                    new PlayerLook(face), useShift) != null;
        });
    }

    private static Direction placementSide(ClientLevel level, BlockPos pos, SharedPlacementSettings settings,
                                           Direction playerDirection) {
        return FillPlanner.placementSide(settings.placeInAir(), ConfigUtils.getFillModeFacing(), playerDirection,
                side -> isValidSide(level, pos, side));
    }

    private static boolean isValidSide(ClientLevel level, BlockPos blockPos, Direction side) {
        BlockPos neighborPos = blockPos.relative(side);
        BlockState neighborState = level.getBlockState(neighborPos);
        return PrinterUtils.canBeClicked(level, neighborPos) && !BlockUtils.isReplaceable(neighborState);
    }
}
