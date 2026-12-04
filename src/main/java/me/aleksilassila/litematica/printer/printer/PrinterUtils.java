package me.aleksilassila.litematica.printer.printer;

import me.aleksilassila.litematica.printer.utils.minecraft.DirectionUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Arrays;

public class PrinterUtils {
    @NotNull
    public static final Minecraft client = Minecraft.getInstance();

    public static Direction[] horizontalDirections = new Direction[]{Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};

    public static Comparable<?> getPropertyByName(BlockState state, String name) {
        for (Property<?> prop : state.getProperties()) {
            if (prop.getName().equalsIgnoreCase(name)) {
                return state.getValue(prop);
            }
        }
        return null;
    }

    public static boolean canBeClicked(ClientLevel world, BlockPos pos) {
        return getOutlineShape(world, pos) != Shapes.empty();
    }

    /** Resolve the same face-center click, look and sneak state as the outgoing placement. */
    public static @Nullable BlockPlaceContext placementInTargetCell(ClientLevel level, LocalPlayer player, BlockPos target,
            BlockPos clicked, Direction face, ItemStack material, BlockItem item, @Nullable PlayerLook look, boolean useShift) {
        var hit = new BlockHitResult(Vec3.atCenterOf(clicked).relative(face, 0.5D), face, clicked, false);
        var context = new BlockPlaceContext(level, player, InteractionHand.MAIN_HAND, material, hit) {
            @Override public Direction getHorizontalDirection() {
                return look == null ? super.getHorizontalDirection() : Direction.fromYRot(look.yaw);
            }
            @Override public boolean isSecondaryUseActive() { return useShift; }
        };
        if (!context.canPlace()) return null;
        var placement = item.updatePlacementContext(context);
        return placement != null && placement.getClickedPos().equals(target) ? placement : null;
    }

    public static boolean placesDryInTargetCell(ClientLevel level, LocalPlayer player, BlockPos target, BlockPos clicked,
            Direction face, ItemStack material, BlockItem item, @Nullable PlayerLook look, boolean useShift) {
        var placement = placementInTargetCell(level, player, target, clicked, face, material, item, look, useShift);
        if (placement == null) return false;
        var state = item.getBlock().getStateForPlacement(placement);
        if (state == null) return false;
        // Plain BlockItem checks survival before applying the stack's state components.
        // Specialized items such as scaffolding have their own placement rules.
        if (item.getClass() == BlockItem.class && !state.canSurvive(level, target)) return false;
        var properties = material.get(DataComponents.BLOCK_STATE);
        return (properties == null ? state : properties.apply(state)).getFluidState().isEmpty();
    }

    public static VoxelShape getOutlineShape(ClientLevel world, BlockPos pos) {
        return world.getBlockState(pos).getShape(world, pos);
    }

    public static Map<Direction, Vec3> getSlabSides(Level world, BlockPos pos, SlabType requiredHalf) {
        return getSlabSides(world, pos, requiredHalf, true);
    }

    public static Map<Direction, Vec3> getSlabSides(Level world, BlockPos pos, SlabType requiredHalf, boolean includeMergeFace) {
        if (requiredHalf == SlabType.DOUBLE) requiredHalf = SlabType.BOTTOM;
        Direction requiredDir = requiredHalf == SlabType.TOP ? Direction.UP : Direction.DOWN;
        Map<Direction, Vec3> sides = new HashMap<>();
        sides.put(requiredDir, Vec3.ZERO);
        Vec3 normal = Vec3.atLowerCornerOf(DirectionUtils.getVector(requiredDir));
        if (includeMergeFace && world.getBlockState(pos).hasProperty(SlabBlock.TYPE)) {
            sides.put(requiredDir.getOpposite(), normal.scale(0.5));
        }
        Vec3 sideOffset = normal.scale(0.25);
        Iterable<Direction> horizontal = includeMergeFace ? Arrays.asList(horizontalDirections) : Direction.Plane.HORIZONTAL;
        for (Direction side : horizontal) {
            BlockState neighborCurrentState = world.getBlockState(pos.relative(side));
            if (neighborCurrentState.hasProperty(SlabBlock.TYPE)) {
                SlabType neighborHalf = neighborCurrentState.getValue(SlabBlock.TYPE);
                if (neighborHalf != SlabType.DOUBLE && neighborHalf != requiredHalf) continue;
            }
            sides.put(side, sideOffset);
        }
        return sides;
    }
}
