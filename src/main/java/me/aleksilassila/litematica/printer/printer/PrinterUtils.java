package me.aleksilassila.litematica.printer.printer;

import me.aleksilassila.litematica.printer.utils.minecraft.DirectionUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;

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
