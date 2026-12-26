package me.aleksilassila.litematica.printer.utils.mods;

import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.data.EntityDataManager;
import fi.dy.masa.litematica.materials.MaterialCache;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacementManager;
import fi.dy.masa.litematica.schematic.placement.SubRegionPlacement;
import fi.dy.masa.litematica.selection.AreaSelection;
import fi.dy.masa.litematica.selection.Box;
import fi.dy.masa.litematica.selection.SelectionMode;
import fi.dy.masa.litematica.util.EasyPlaceProtocol;
import fi.dy.masa.litematica.util.PlacementHandler;
import fi.dy.masa.litematica.util.RayTraceUtils;
import fi.dy.masa.litematica.util.WorldUtils;
import fi.dy.masa.litematica.world.SchematicWorldHandler;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.utils.minecraft.BlockStateUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;


@SuppressWarnings("BooleanMethodIsAlwaysInverted")
public class LitematicaUtils {
    public static ItemStack schematicPickStack(Minecraft client) {
        return schematicPickStack(client, true);
    }

    public static ItemStack schematicPickStack(Minecraft client, boolean closest) {
        double range = WorldUtils.getValidBlockRange(client);
        BlockPos pos = closest
                ? RayTraceUtils.getSchematicWorldTraceIfClosestNoFluids(client.level, client.player, range)
                : RayTraceUtils.getFurthestSchematicWorldBlockBeforeVanilla(client.level, client.player, range, true);
        if (pos == null) return ItemStack.EMPTY;
        var schematic = SchematicWorldHandler.getSchematicWorld();
        if (schematic == null) return ItemStack.EMPTY;
        return MaterialCache.getInstance().getRequiredBuildItemForState(schematic.getBlockState(pos), schematic, pos);
    }

    public static boolean isPositionWithinRange(BlockPos pos) {
        return DataManager.getRenderLayerRange().isPositionWithinRange(pos);
    }

    /** Only V3 can override a hinge forced by neighbors. A manually selected V3 does not confirm server support. */
    public static boolean canSetDoorHinge() {
        if (!Configs.Print.EASY_PLACE_PROTOCOL.getBooleanValue()
                || PlacementHandler.getEffectiveProtocolVersion() != EasyPlaceProtocol.V3) return false;
        if (Minecraft.getInstance().getSingleplayerServer() != null) return singleplayerDecoderEnabled();
        //#if MC >= 260400
        //$$ return DataManager.getInstance().hasServuxServer() || EntityDataManager.getInstance().hasServuxServer();
        //#else
        return DataManager.hasServuxServer() || EntityDataManager.getInstance().hasServuxServer();
        //#endif
    }

    private static boolean singleplayerDecoderEnabled() {
        return fi.dy.masa.litematica.config.Configs.Generic.EASY_PLACE_MODE.getBooleanValue()
                && fi.dy.masa.litematica.config.Configs.Generic.EASY_PLACE_SP_HANDLING.getBooleanValue();
    }

    @SuppressWarnings("deprecation")
    public static Vec3 usePrecisionPlacement(BlockPos pos, BlockState stateSchematic) {
        // A first bamboo placement yields a shoot, which has none of the stalk's properties.
        if (Configs.Print.EASY_PLACE_PROTOCOL.getBooleanValue() && !BlockStateUtils.isBambooPlant(stateSchematic)) {
            // Litematica's automatic singleplayer V3 route needs its integrated decoder enabled.
            if (Minecraft.getInstance().getSingleplayerServer() != null
                    && fi.dy.masa.litematica.config.Configs.Generic.EASY_PLACE_PROTOCOL.getOptionListValue() == EasyPlaceProtocol.AUTO
                    && !singleplayerDecoderEnabled()) {
                return null;
            }
            EasyPlaceProtocol protocol = PlacementHandler.getEffectiveProtocolVersion();
            Vec3 hitPos = Vec3.atLowerCornerOf(pos);
            if (protocol == EasyPlaceProtocol.V3) {
                // V3 编码保留 Y。原版在解码前先按点击高度判断是否合并侧面的同材上半砖。
                if (stateSchematic.getBlock() instanceof SlabBlock && stateSchematic.getValue(SlabBlock.TYPE) == SlabType.TOP
                        && !Configs.Print.PLACE_IN_AIR.getBooleanValue()) {
                    hitPos = hitPos.add(0, 0.625, 0);
                }
                //#if MC > 260100
                //$$ Vec3 encoded = fi.dy.masa.litematica.util.EasyPlaceUtils.applyPlacementProtocolV3(pos, stateSchematic, hitPos);
                //#else
                Vec3 encoded = fi.dy.masa.litematica.util.WorldUtils.applyPlacementProtocolV3(pos, stateSchematic, hitPos);
                //#endif
                // 未编码任何属性时返回 null，避免用目标格角点覆盖支撑面的真实点击坐标。
                return encoded == null || encoded.equals(hitPos) ? null : encoded;
            } else if (protocol == EasyPlaceProtocol.V2) {
                // Carpet Accurate Block placements protocol support, plus slab support
                //#if MC > 260100
                //$$ Vec3 encoded = fi.dy.masa.litematica.util.EasyPlaceUtils.applyCarpetProtocolHitVec(pos, stateSchematic, hitPos);
                //#else
                Vec3 encoded = fi.dy.masa.litematica.util.WorldUtils.applyCarpetProtocolHitVec(pos, stateSchematic, hitPos);
                //#endif
                return encoded == null || encoded.equals(hitPos) ? null : encoded;
            }
        }
        return null;
    }
    /**
     * 判断位置是否位于当前加载的投影范围内。
     *
     * @param pos 要检测的方块位置
     * @return 如果位置属于图纸结构的一部分，则返回 true，否则返回 false
     */
    public static boolean isSchematicBlock(BlockPos pos) {
        SchematicPlacementManager schematicPlacementManager = DataManager.getSchematicPlacementManager();
        List<SchematicPlacementManager.PlacementPart> allPlacementsTouchingChunk = schematicPlacementManager.getAllPlacementsTouchingChunk(pos);

        for (SchematicPlacementManager.PlacementPart placementPart : allPlacementsTouchingChunk) {
            //#if MC > 260100
            //$$ if (placementPart.getBox().contains(pos)) {
            //#else
            if (placementPart.getBox().containsPos(pos)) {
            //#endif
                return true;
            }
        }
        return false;
    }

    private static Box resolveSimpleSelectionBox(AreaSelection selection) {
        Box selected = selection.getSelectedSubRegionBox();
        if (selected != null) return selected;
        Box named = selection.getSubRegionBox(DataManager.getSimpleArea().getName());
        if (named != null) return named;
        List<Box> boxes = selection.getAllSubRegionBoxes();
        return boxes.isEmpty() ? null : boxes.getFirst();
    }

    public static boolean isWithinSelection1ModeRange(BlockPos pos) {
        AreaSelection selection = DataManager.getSelectionManager().getCurrentSelection();
        if (selection == null) return false;
        if (DataManager.getSelectionManager().getSelectionMode() == SelectionMode.NORMAL) {
            List<Box> arr = selection.getAllSubRegionBoxes();
            for (Box box : arr) {
                if (comparePos(box, pos)) {
                    return true;
                }
            }
            return false;
        } else {
            return comparePos(resolveSimpleSelectionBox(selection), pos);
        }
    }

    public static Predicate<BlockPos> createSelection1RangePredicate() {
        AreaSelection selection = DataManager.getSelectionManager().getCurrentSelection();
        if (selection == null) return pos -> false;
        if (DataManager.getSelectionManager().getSelectionMode() == SelectionMode.NORMAL) {
            List<Box> arr = selection.getAllSubRegionBoxes();
            List<Bounds> bounds = new ArrayList<>(arr.size());
            for (Box box : arr) {
                Bounds bound = Bounds.from(box);
                if (bound != null) {
                    bounds.add(bound);
                }
            }
            return pos -> {
                for (Bounds bound : bounds) {
                    if (bound.contains(pos)) {
                        return true;
                    }
                }
                return false;
            };
        } else {
            Bounds bounds = Bounds.from(resolveSimpleSelectionBox(selection));
            return bounds == null ? pos -> false : bounds::contains;
        }
    }

    public static List<PrinterBox> createSelection1Boxes() {
        AreaSelection selection = DataManager.getSelectionManager().getCurrentSelection();
        if (selection == null) return List.of();
        List<PrinterBox> result = new ArrayList<>();
        if (DataManager.getSelectionManager().getSelectionMode() == SelectionMode.NORMAL) {
            List<Box> boxes = selection.getAllSubRegionBoxes();
            for (Box box : boxes) {
                Bounds bounds = Bounds.from(box);
                if (bounds != null) {
                    result.add(bounds.toPrinterBox());
                }
            }
        } else {
            Bounds bounds = Bounds.from(resolveSimpleSelectionBox(selection));
            if (bounds != null) {
                result.add(bounds.toPrinterBox());
            }
        }
        return result;
    }

    public static List<PrinterBox> createSchematicPlacementBoxes() {
        List<PrinterBox> result = new ArrayList<>();
        SchematicPlacementManager manager = DataManager.getSchematicPlacementManager();
        for (SchematicPlacement placement : manager.getAllSchematicsPlacements()) {
            if (!placement.matchesRequirement(SubRegionPlacement.RequiredEnabled.RENDERING_ENABLED)) {
                continue;
            }
            Map<String, Box> boxes = placement.getSubRegionBoxes(
                    SubRegionPlacement.RequiredEnabled.RENDERING_ENABLED
            );
            for (Box box : boxes.values()) {
                Bounds bounds = Bounds.from(box);
                if (bounds != null) {
                    result.add(bounds.toPrinterBox());
                }
            }
        }
        return result;
    }

    public static PrinterBox clampToRenderLayer(PrinterBox box) {
        if (box == null) {
            return null;
        }
        var clamped = DataManager.getRenderLayerRange().getClampedArea(
                box.minX,
                box.minY,
                box.minZ,
                box.maxX,
                box.maxY,
                box.maxZ
        );
        if (clamped == null) {
            return null;
        }
        //#if MC > 260100
        //$$ int minX = clamped.minX();
        //$$ int minY = clamped.minY();
        //$$ int minZ = clamped.minZ();
        //$$ int maxX = clamped.maxX();
        //$$ int maxY = clamped.maxY();
        //$$ int maxZ = clamped.maxZ();
        //#else
        int minX = clamped.getMinValueForAxis(Direction.Axis.X);
        int minY = clamped.getMinValueForAxis(Direction.Axis.Y);
        int minZ = clamped.getMinValueForAxis(Direction.Axis.Z);
        int maxX = clamped.getMaxValueForAxis(Direction.Axis.X);
        int maxY = clamped.getMaxValueForAxis(Direction.Axis.Y);
        int maxZ = clamped.getMaxValueForAxis(Direction.Axis.Z);
        //#endif
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            return null;
        }
        return new PrinterBox(
                minX,
                minY,
                minZ,
                maxX,
                maxY,
                maxZ
        );
    }

    static boolean comparePos(Box box, BlockPos pos) {
        if (box == null || box.getPos1() == null || box.getPos2() == null || pos == null) return false;
        BlockPos pos1 = box.getPos1();
        BlockPos pos2 = box.getPos2();
        int minX = Math.min(pos1.getX(), pos2.getX());
        int minY = Math.min(pos1.getY(), pos2.getY());
        int minZ = Math.min(pos1.getZ(), pos2.getZ());
        int maxX = Math.max(pos1.getX(), pos2.getX());
        int maxY = Math.max(pos1.getY(), pos2.getY());
        int maxZ = Math.max(pos1.getZ(), pos2.getZ());
        return pos.getX() >= minX && pos.getX() <= maxX
                && pos.getY() >= minY && pos.getY() <= maxY
                && pos.getZ() >= minZ && pos.getZ() <= maxZ;
    }

    private record Bounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        static Bounds from(Box box) {
            if (box == null || box.getPos1() == null || box.getPos2() == null) {
                return null;
            }
            BlockPos pos1 = box.getPos1();
            BlockPos pos2 = box.getPos2();
            return new Bounds(
                    Math.min(pos1.getX(), pos2.getX()),
                    Math.min(pos1.getY(), pos2.getY()),
                    Math.min(pos1.getZ(), pos2.getZ()),
                    Math.max(pos1.getX(), pos2.getX()),
                    Math.max(pos1.getY(), pos2.getY()),
                    Math.max(pos1.getZ(), pos2.getZ())
            );
        }

        PrinterBox toPrinterBox() {
            return new PrinterBox(this.minX, this.minY, this.minZ, this.maxX, this.maxY, this.maxZ);
        }

        boolean contains(BlockPos pos) {
            if (pos == null) {
                return false;
            }
            return pos.getX() >= minX && pos.getX() <= maxX
                    && pos.getY() >= minY && pos.getY() <= maxY
                    && pos.getZ() >= minZ && pos.getZ() <= maxZ;
        }
    }
}
