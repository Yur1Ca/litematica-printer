package me.aleksilassila.litematica.printer.utils;

import fi.dy.masa.malilib.config.options.ConfigOptionList;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.enums.*;
import me.aleksilassila.litematica.printer.utils.minecraft.PlayerUtils;
import me.aleksilassila.litematica.printer.utils.mods.LitematicaUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;

import java.util.function.Predicate;

public class ConfigUtils {
    @NotNull
    public static final Minecraft client = Minecraft.getInstance();

    public static boolean isEnable() {
        return Configs.Core.WORK_SWITCH.getBooleanValue();
    }

    public static boolean isMultiMode() {
        return Configs.Core.WORK_MODE.getOptionListValue().equals(WorkingModeType.MULTI);
    }

    public static boolean isSingleMode() {
        return Configs.Core.WORK_MODE.getOptionListValue().equals(WorkingModeType.SINGLE);
    }

    public static boolean isPrintMode() {
        if (isMultiMode()) {
            return Configs.Core.PRINT.getBooleanValue();
        }
        return Configs.Core.WORK_MODE_TYPE.getOptionListValue() == PrintModeType.PRINTER;
    }

    public static boolean isMineMode() {
        if (isMultiMode()) {
            return Configs.Core.MINE.getBooleanValue();
        }
        return Configs.Core.WORK_MODE_TYPE.getOptionListValue() == PrintModeType.MINE;
    }

    public static boolean isFillMode() {
        if (isMultiMode()) {
            return Configs.Core.FILL.getBooleanValue();
        }
        return Configs.Core.WORK_MODE_TYPE.getOptionListValue() == PrintModeType.FILL;
    }

    public static boolean isFluidMode() {
        if (isMultiMode()) {
            return Configs.Core.FLUID.getBooleanValue();
        }
        return Configs.Core.WORK_MODE_TYPE.getOptionListValue() == PrintModeType.FLUID;
    }

    public static boolean isCoverMode() {
        if (isMultiMode()) {
            return Configs.Core.COVER.getBooleanValue();
        }
        return Configs.Core.WORK_MODE_TYPE.getOptionListValue() == PrintModeType.COVER;
    }

    public static boolean isBedrockMode() {
        if (isMultiMode()) {
            return Configs.Hotkeys.BEDROCK.getBooleanValue();
        }
        return Configs.Core.WORK_MODE_TYPE.getOptionListValue() == PrintModeType.BEDROCK;
    }

    public static int getPlaceCooldown() {
        return Configs.Placement.PLACE_COOLDOWN.getIntegerValue();
    }

    public static int getBreakCooldown() {
        return Configs.Break.BREAK_COOLDOWN.getIntegerValue();
    }

    public static int getWorkRange() {
        return Configs.Core.WORK_RANGE.getIntegerValue();
    }

    public static boolean canInteracted(BlockPos blockPos) {
        double workRange = getWorkRange();
        if (Configs.Core.CHECK_PLAYER_INTERACTION_RANGE.getBooleanValue()) {
            if (client.player != null && !PlayerUtils.isWithinBlockInteractionRange(client.player, blockPos, 1F)) {
                return false;
            }
        }
        return isWithinWorkRange(blockPos, workRange);
    }

    public static boolean isWithinWorkRange(BlockPos blockPos, double workRange) {
        if (Configs.Core.ITERATOR_SHAPE.getOptionListValue() instanceof RadiusShapeType radiusShapeType) {
            return switch (radiusShapeType) {
                case SPHERE -> PlayerUtils.isWithinWorkInteractedEuclideanRange(blockPos, workRange);
                case OCTAHEDRON -> PlayerUtils.isWithinWorkInteractedManhattanRange(blockPos, workRange);
                case CUBE -> PlayerUtils.isWithinWorkInteractedCubeRange(blockPos, workRange);
            };
        }
        return true;
    }

    /** Captures the same range rules for a scan pass or a short forecast of player movement. */
    public record InteractionRange(RadiusShapeType shape, double work, double physical) {
        private static InteractionRange cached;

        public static InteractionRange current(LocalPlayer player) {
            RadiusShapeType shape = Configs.Core.ITERATOR_SHAPE.getOptionListValue() instanceof RadiusShapeType value ? value : null;
            double physical = Configs.Core.CHECK_PLAYER_INTERACTION_RANGE.getBooleanValue()
                    ? player.blockInteractionRange() + 1.0D : Double.POSITIVE_INFINITY;
            double work = getWorkRange();
            var current = cached;
            if (current != null && current.shape == shape && current.work == work && current.physical == physical) return current;
            return cached = new InteractionRange(shape, work, physical);
        }

        public boolean blockCentered() {
            return this.shape == RadiusShapeType.CUBE || this.shape == RadiusShapeType.OCTAHEDRON;
        }

        public boolean contains(BlockPos pos, double eyeX, double eyeY, double eyeZ, int feetY) {
            int x = pos.getX(), y = pos.getY(), z = pos.getZ();
            if (Double.isFinite(this.physical)) {
                double dx = Math.max(Math.max(x - eyeX, eyeX - (x + 1.0D)), 0.0D);
                double dy = Math.max(Math.max(y - eyeY, eyeY - (y + 1.0D)), 0.0D);
                double dz = Math.max(Math.max(z - eyeZ, eyeZ - (z + 1.0D)), 0.0D);
                if (dx * dx + dy * dy + dz * dz >= this.physical * this.physical) return false;
            }
            if (this.shape == null) return true;
            return switch (this.shape) {
                case SPHERE -> {
                    double dx = eyeX - (x + 0.5D), dy = eyeY - (y + 0.5D), dz = eyeZ - (z + 0.5D);
                    yield dx * dx + dy * dy + dz * dz <= this.work * this.work;
                }
                case OCTAHEDRON -> Math.abs(x - (int) Math.floor(eyeX)) + Math.abs(y - feetY)
                        + Math.abs(z - (int) Math.floor(eyeZ)) <= this.work;
                case CUBE -> Math.abs(x - (int) Math.floor(eyeX)) <= this.work && Math.abs(y - feetY) <= this.work
                        && Math.abs(z - (int) Math.floor(eyeZ)) <= this.work;
            };
        }
    }

    public static Predicate<BlockPos> createCanInteractPredicate() {
        LocalPlayer player = client.player;
        if (player == null) return pos -> false;
        var range = InteractionRange.current(player);
        if (!range.blockCentered() && range.shape() == null && !Double.isFinite(range.physical())) return pos -> true;
        BlockPos feet = range.blockCentered() ? player.blockPosition() : BlockPos.ZERO;
        if (range.blockCentered() && !Double.isFinite(range.physical())) {
            return pos -> range.contains(pos, feet.getX(), 0, feet.getZ(), feet.getY());
        }
        Vec3 eye = player.getEyePosition();
        return pos -> range.contains(pos, eye.x, eye.y, eye.z, feet.getY());
    }

    public static boolean isPositionInSelectionRange(Player player, @NotNull BlockPos pos, ConfigOptionList selectionTypeConfig) {
        if (player == null || selectionTypeConfig == null) {
            return false;
        }
        if (!(selectionTypeConfig.getOptionListValue() instanceof SelectionType selectionType)) {
            return false;
        }
        return switch (selectionType) {
            case LITEMATICA_RENDER_LAYER -> LitematicaUtils.isPositionWithinRange(pos);
            case LITEMATICA_SELECTION_BELOW_PLAYER -> pos.getY() <= Math.floor(player.getY());
            case LITEMATICA_SELECTION_ABOVE_PLAYER -> pos.getY() >= Math.ceil(player.getY());
            default -> true;
        };
    }

    public static Direction getFillModeFacing() {
        if (Configs.Fill.FILL_BLOCK_FACING.getOptionListValue() instanceof FillModeFacingType fillModeFacingType) {
            return switch (fillModeFacingType) {
                case DOWN -> Direction.DOWN;
                case UP -> Direction.UP;
                case WEST -> Direction.WEST;
                case EAST -> Direction.EAST;
                case NORTH -> Direction.NORTH;
                case SOUTH -> Direction.SOUTH;
                default -> null;
            };
        }
        return null;
    }

    public static float getBreakProgressThreshold() {
        int value = Configs.Break.BREAK_PROGRESS_THRESHOLD.getIntegerValue();
        if (value < 70) {
            value = 70;
        } else if (value > 100) {
            value = 100;
        }
        return (float) value / 100;
    }

}
