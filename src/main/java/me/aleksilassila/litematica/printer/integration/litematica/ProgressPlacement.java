package me.aleksilassila.litematica.printer.integration.litematica;

import fi.dy.masa.litematica.config.Configs;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.schematic.container.LitematicaBlockStateContainer;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import fi.dy.masa.litematica.schematic.placement.SubRegionPlacement;
import fi.dy.masa.litematica.selection.Box;
import fi.dy.masa.litematica.util.PositionUtils;
import fi.dy.masa.litematica.util.ReplaceBehavior;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;

import java.util.LinkedHashMap;
import java.util.Map;

/** Reads the selected placement even when Litematica has no projected chunk for it. */
public final class ProgressPlacement {
    private ProgressPlacement() {
    }

    public static SchematicPlacement selected() {
        var placement = DataManager.getSchematicPlacementManager().getSelectedSchematicPlacement();
        return placement != null && placement.isEnabled() ? placement : null;
    }

    public static ReplaceBehavior replaceBehavior() {
        return (ReplaceBehavior) Configs.Generic.PLACEMENT_REPLACE_BEHAVIOR.getOptionListValue();
    }

    public static Map<String, Region> regions(SchematicPlacement placement) {
        Map<String, Region> regions = new LinkedHashMap<>();
        var schematic = placement.getSchematic();
        placement.getSubRegionBoxes(SubRegionPlacement.RequiredEnabled.PLACEMENT_ENABLED).forEach((name, box) -> {
            var container = schematic.getSubRegionContainer(name);
            var size = schematic.getAreaSizeAsVec3i(name);
            if (container == null || size == null) {
                return;
            }

            var subRegion = placement.getRelativeSubRegionPlacement(name);
            var end = PositionUtils.getRelativeEndPositionFromAreaSize(size);
            var offset = PositionUtils.getMinCorner(BlockPos.ZERO, end);
            var origin = PositionUtils.getTransformedPlacementPosition(offset, placement, subRegion)
                    .offset(box.getPos1());
            var axisX = PositionUtils.getTransformedPlacementPosition(new BlockPos(1, 0, 0), placement, subRegion);
            var axisZ = PositionUtils.getTransformedPlacementPosition(new BlockPos(0, 0, 1), placement, subRegion);
            var subMirror = subRegion.getMirror();
            var rotation = placement.getRotation();
            // The projected world applies both mirrors before the combined rotation.
            if (subMirror != Mirror.NONE
                    && (rotation == Rotation.CLOCKWISE_90 || rotation == Rotation.COUNTERCLOCKWISE_90)) {
                subMirror = subMirror == Mirror.FRONT_BACK ? Mirror.LEFT_RIGHT : Mirror.FRONT_BACK;
            }
            regions.put(name, new Region(box, container, origin, axisX, axisZ, placement.getMirror(), subMirror,
                    rotation.getRotated(subRegion.getRotation())));
        });
        return regions;
    }

    public record Region(Box box, LitematicaBlockStateContainer container, BlockPos origin, BlockPos axisX,
                         BlockPos axisZ, Mirror mirror, Mirror subMirror, Rotation rotation) {
        public void readSection(BlockState[] expected, int baseX, int baseY, int baseZ, ReplaceBehavior replace) {
            var first = box.getPos1();
            var last = box.getPos2();
            int minX = Math.max(baseX, Math.min(first.getX(), last.getX()));
            int minY = Math.max(baseY, Math.min(first.getY(), last.getY()));
            int minZ = Math.max(baseZ, Math.min(first.getZ(), last.getZ()));
            int maxX = Math.min(baseX + 15, Math.max(first.getX(), last.getX()));
            int maxY = Math.min(baseY + 15, Math.max(first.getY(), last.getY()));
            int maxZ = Math.min(baseZ + 15, Math.max(first.getZ(), last.getZ()));

            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    for (int x = minX; x <= maxX; x++) {
                        int index = ((y - baseY) << 8) | ((z - baseZ) << 4) | (x - baseX);
                        if (replace == ReplaceBehavior.NONE && expected[index] != null) {
                            continue;
                        }
                        int dx = x - origin.getX();
                        int dz = z - origin.getZ();
                        // The inverse of an orthogonal rotation/mirror is its transpose.
                        BlockState state = container.get(dx * axisX.getX() + dz * axisX.getZ(),
                                y - origin.getY(), dx * axisZ.getX() + dz * axisZ.getZ());
                        if (state.is(Blocks.STRUCTURE_VOID)) {
                            continue;
                        }
                        if (state.isAir()) {
                            if (replace == ReplaceBehavior.ALL) {
                                expected[index] = null;
                            }
                            continue;
                        }
                        if (mirror != Mirror.NONE) {
                            state = state.mirror(mirror);
                        }
                        if (subMirror != Mirror.NONE) {
                            state = state.mirror(subMirror);
                        }
                        if (rotation != Rotation.NONE) {
                            state = state.rotate(rotation);
                        }
                        expected[index] = state;
                    }
                }
            }
        }
    }
}
