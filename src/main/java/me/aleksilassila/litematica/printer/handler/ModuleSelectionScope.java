package me.aleksilassila.litematica.printer.handler;

import fi.dy.masa.malilib.config.options.ConfigOptionList;
import me.aleksilassila.litematica.printer.enums.SelectionType;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/** Converts Litematica selections and render layers into a cached scan scope. */
final class ModuleSelectionScope {
    private final FeatureModuleBase owner;
    @Nullable private final ConfigOptionList selectionConfig;
    @Nullable private ScopeCacheKey cachedKey;
    private boolean scanning;
    @Nullable private List<PrinterBox> scanPlacements;
    private List<PrinterBox> cachedBoxes = List.of();

    ModuleSelectionScope(FeatureModuleBase owner, @Nullable ConfigOptionList selectionConfig) {
        this.owner = owner;
        this.selectionConfig = selectionConfig;
    }

    void clearCache() {
        this.scanPlacements = null;
        this.cachedKey = null;
        this.cachedBoxes = List.of();
    }

    void beginScan() {
        this.scanning = true;
    }

    void endScan() {
        this.scanning = false;
        this.scanPlacements = null;
    }

    @Nullable PrinterBox enclosingBox(PrinterBox interactionBox) {
        return PrinterBox.enclosing(this.boxes(interactionBox));
    }

    List<PrinterBox> boxes(PrinterBox interactionBox) {
        if (interactionBox == null) return List.of();
        SelectionType selectionType = this.currentSelectionType();
        PrinterBox selectionBounds = this.clampToConfiguredSelection(interactionBox, selectionType);
        if (selectionBounds == null) return List.of();
        List<PrinterBox> baseBoxes;
        if (this.owner.isSchematicBlockHandler()) {
            // Only share the placement enumeration during one synchronous pass. Layer and player bounds stay live.
            baseBoxes = this.scanPlacements;
            if (baseBoxes == null) {
                baseBoxes = this.owner.litematica.createSchematicPlacementBoxes();
                if (this.scanning) {
                    baseBoxes = List.copyOf(baseBoxes);
                    this.scanPlacements = baseBoxes;
                }
            }
        } else if (this.owner.requiresSelection1ModeRangeCheck()) {
            baseBoxes = this.owner.litematica.createSelectionBoxes();
        } else {
            baseBoxes = List.of(interactionBox);
        }
        // Selection corners and enabled placements can change while the player stays still.
        ScopeCacheKey cacheKey = cacheKey(interactionBox, selectionType, selectionBounds, baseBoxes);
        if (cacheKey.equals(this.cachedKey)) return this.cachedBoxes;
        List<PrinterBox> result = new ArrayList<>(baseBoxes.size());
        for (PrinterBox baseBox : baseBoxes) {
            PrinterBox bounded = intersect(selectionBounds, baseBox);
            if (bounded != null) result.add(bounded);
        }
        this.cachedKey = cacheKey;
        this.cachedBoxes = result.isEmpty() ? List.of() : List.copyOf(result);
        return this.cachedBoxes;
    }

    static ScopeCacheKey cacheKey(
            PrinterBox interactionBox,
            @Nullable SelectionType selectionType,
            @Nullable PrinterBox selectionBounds,
            List<PrinterBox> sourceBoxes
    ) {
        return new ScopeCacheKey(interactionBox, selectionType, selectionBounds, sourceBoxes);
    }

    boolean contains(BlockPos pos) {
        if (!this.owner.isSchematicBlockHandler()
                && this.owner.requiresSelection1ModeRangeCheck()
                && !this.owner.litematica.isWithinSelectionRange(pos)) {
            return false;
        }
        return this.selectionConfig == null
                || ConfigUtils.isPositionInSelectionRange(this.owner.player, pos, this.selectionConfig);
    }

    Predicate<BlockPos> predicate() {
        Predicate<BlockPos> selection1 = this.owner.isSchematicBlockHandler()
                || !this.owner.requiresSelection1ModeRangeCheck()
                ? pos -> true : this.owner.litematica.selectionRangePredicate();
        Predicate<BlockPos> configured = this.configuredPredicate();
        return pos -> selection1.test(pos) && configured.test(pos);
    }

    private Predicate<BlockPos> configuredPredicate() {
        if (this.selectionConfig == null) return pos -> true;
        if (!(this.selectionConfig.getOptionListValue() instanceof SelectionType selectionType)) {
            return pos -> false;
        }
        LocalPlayer player = this.owner.player;
        return switch (selectionType) {
            case LITEMATICA_SELECTION -> pos -> true;
            case LITEMATICA_RENDER_LAYER -> this.owner.litematica::isPositionWithinRenderLayer;
            case LITEMATICA_SELECTION_BELOW_PLAYER -> player == null
                    ? pos -> false : below((int) Math.floor(player.getY()));
            case LITEMATICA_SELECTION_ABOVE_PLAYER -> player == null
                    ? pos -> false : above((int) Math.ceil(player.getY()));
        };
    }

    private @Nullable PrinterBox clampToConfiguredSelection(PrinterBox box, @Nullable SelectionType selectionType) {
        if (this.selectionConfig == null) return box;
        if (selectionType == null) return null;
        LocalPlayer player = this.owner.player;
        return switch (selectionType) {
            case LITEMATICA_SELECTION -> box;
            case LITEMATICA_RENDER_LAYER -> this.owner.litematica.clampToRenderLayer(box);
            case LITEMATICA_SELECTION_BELOW_PLAYER -> player == null
                    ? null : clipMaximumY(box, (int) Math.floor(player.getY()));
            case LITEMATICA_SELECTION_ABOVE_PLAYER -> player == null
                    ? null : clipMinimumY(box, (int) Math.ceil(player.getY()));
        };
    }

    private static Predicate<BlockPos> below(int y) {
        return pos -> pos.getY() <= y;
    }

    private static Predicate<BlockPos> above(int y) {
        return pos -> pos.getY() >= y;
    }

    private static @Nullable PrinterBox clipMaximumY(PrinterBox box, int maxY) {
        int clipped = Math.min(box.maxY, maxY);
        return clipped < box.minY ? null
                : new PrinterBox(box.minX, box.minY, box.minZ, box.maxX, clipped, box.maxZ);
    }

    private static @Nullable PrinterBox clipMinimumY(PrinterBox box, int minY) {
        int clipped = Math.max(box.minY, minY);
        return clipped > box.maxY ? null
                : new PrinterBox(box.minX, clipped, box.minZ, box.maxX, box.maxY, box.maxZ);
    }

    private static @Nullable PrinterBox intersect(PrinterBox first, PrinterBox second) {
        int minX = Math.max(first.minX, second.minX), minY = Math.max(first.minY, second.minY);
        int minZ = Math.max(first.minZ, second.minZ), maxX = Math.min(first.maxX, second.maxX);
        int maxY = Math.min(first.maxY, second.maxY), maxZ = Math.min(first.maxZ, second.maxZ);
        return minX > maxX || minY > maxY || minZ > maxZ ? null
                : new PrinterBox(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private @Nullable SelectionType currentSelectionType() {
        return this.selectionConfig != null
                && this.selectionConfig.getOptionListValue() instanceof SelectionType selectionType
                ? selectionType : null;
    }

    record ScopeCacheKey(
            PrinterBox interactionBox,
            @Nullable SelectionType selectionType,
            @Nullable PrinterBox selectionBounds,
            List<PrinterBox> sourceBoxes
    ) {
        ScopeCacheKey {
            Objects.requireNonNull(interactionBox, "interactionBox");
            sourceBoxes = List.copyOf(sourceBoxes);
        }
    }
}
