package me.aleksilassila.litematica.printer.printer.action;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class ClickAction extends Action {
    public static ClickAction forBlockTransformation(@Nullable LocalPlayer player) {
        var action = new ClickAction();
        if (player != null && player.getOffhandItem().has(DataComponents.BLOCKS_ATTACKS)) {
            action.setShift();
        }
        return action;
    }

    @Override
    public boolean queueAction(
            @NotNull ActionPort actionBroker,
            @NotNull BlockPos blockPos,
            @NotNull Direction side,
            boolean useShift,
            @NotNull LocalPlayer player,
            @Nullable Item[] expectedItems
    ) {
        return actionBroker.queueClick(
                blockPos,
                side,
                getSides().get(side),
                Boolean.TRUE.equals(this.getShift()),
                this.clickRepeatCount,
                expectedItems,
                ActionPort.ActionSource.PRINT
        );
    }

    @Override
    public @Nullable Item[] getRequiredItems(Block backup) {
        return this.clickItems;
    }

    /**
     * 获取有效的侧面。
     * <p>
     * 遍历所有侧面并返回第一个可用的方向，
     * 如果没有可用的侧面，则返回 null 。
     *
     * @param world 当前的 ClientLevel 实例
     * @param pos   块的位置
     * @return 第一个有效侧面，如果不存在则返回 null
     */
    @Override
    public @Nullable Direction getValidSide(ClientLevel world, BlockPos pos) {
        for (Direction side : getOrderedSides()) {
            return side;
        }
        return null;
    }
}
