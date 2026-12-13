package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.integration.litematica.LitematicaAdapter;
import me.aleksilassila.litematica.printer.printer.PrinterBox;
import me.aleksilassila.litematica.printer.utils.minecraft.PlayerUtils;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

import static me.aleksilassila.litematica.printer.core.diagnostics.RuntimeTiming.Reason.*;

/** Snapshot of the inputs that can invalidate a completed candidate scan. */
final class BedrockSourceEligibility {
    private Vec3 sourceEyePosition;
    private int sourceWorkRange;
    private Object sourceRangeShape;
    private boolean sourceInteractionCheck;
    private double sourceInteractionRange;
    private boolean sourceSideEnabled;
    private List<String> sourceWhitelist = List.of();

    boolean initialized() { return this.sourceEyePosition != null; }

    void reset() { this.sourceEyePosition = null; }

    boolean matchesWhitelist(List<String> whitelist) { return this.sourceWhitelist.equals(whitelist); }

    boolean changed(LocalPlayer player, BedrockScanMetrics metrics) {
        if (!this.sourceEyePosition.equals(player.getEyePosition())) {
            metrics.event(BEDROCK_RESET_EYE);
            return true;
        }
        boolean changed = this.sourceWorkRange != Configs.Core.WORK_RANGE.getIntegerValue()
                || this.sourceRangeShape != Configs.Core.ITERATOR_SHAPE.getOptionListValue()
                || this.sourceInteractionCheck != Configs.Core.CHECK_PLAYER_INTERACTION_RANGE.getBooleanValue()
                || Double.compare(this.sourceInteractionRange, this.currentInteractionRange()) != 0
                || this.sourceSideEnabled != Configs.Bedrock.BEDROCK_ALLOW_SIDE.getBooleanValue();
        if (changed) metrics.event(BEDROCK_RESET_SETTINGS);
        return changed;
    }

    void captureWhitelist(List<String> whitelist) {
        this.sourceWhitelist = List.copyOf(whitelist);
    }

    void capture(LocalPlayer player) {
        this.sourceEyePosition = player.getEyePosition();
        this.sourceWorkRange = Configs.Core.WORK_RANGE.getIntegerValue();
        this.sourceRangeShape = Configs.Core.ITERATOR_SHAPE.getOptionListValue();
        this.sourceInteractionCheck = Configs.Core.CHECK_PLAYER_INTERACTION_RANGE.getBooleanValue();
        this.sourceInteractionRange = this.currentInteractionRange();
        this.sourceSideEnabled = Configs.Bedrock.BEDROCK_ALLOW_SIDE.getBooleanValue();
    }

    private double currentInteractionRange() {
        return Configs.Core.CHECK_PLAYER_INTERACTION_RANGE.getBooleanValue()
                ? PlayerUtils.getPlayerBlockInteractionRange() : 0.0D;
    }

    /** Clip discovery to the same selection checked live below, before traversing its volume. */
    static List<PrinterBox> selectedSourceBoxes(PrinterBox interactionBox, LitematicaAdapter litematica) {
        List<PrinterBox> selected = new ArrayList<>();
        for (PrinterBox box : litematica.createSelectionBoxes()) {
            int minX = Math.max(box.minX, interactionBox.minX);
            int minY = Math.max(box.minY, interactionBox.minY);
            int minZ = Math.max(box.minZ, interactionBox.minZ);
            int maxX = Math.min(box.maxX, interactionBox.maxX);
            int maxY = Math.min(box.maxY, interactionBox.maxY);
            int maxZ = Math.min(box.maxZ, interactionBox.maxZ);
            if (minX <= maxX && minY <= maxY && minZ <= maxZ) {
                selected.add(new PrinterBox(minX, minY, minZ, maxX, maxY, maxZ));
            }
        }
        return selected;
    }

    // Keep the same short-circuit order as the live filter. No world re-reads for diagnostics.
    static boolean passes(ClientLevel level, BlockPos pos, LitematicaAdapter litematica, BedrockScanMetrics metrics) {
        if (pos == null || !BedrockEnvironment.canInteract(pos)) metrics.event(BEDROCK_FILTER_RANGE);
        else if (!litematica.isWithinSelectionRange(pos)) metrics.event(BEDROCK_FILTER_SELECTION);
        else if (!BedrockTargetBlocks.isTargetBlock(level.getBlockState(pos))) metrics.event(BEDROCK_FILTER_BLOCK);
        else return true;
        return false;
    }

    static boolean drop(PrinterBox box, ClientLevel level, BlockPos pos, LitematicaAdapter litematica,
                        BedrockScanMetrics metrics) {
        if (!box.contains(pos)) metrics.event(BEDROCK_DROP_RANGE);
        else if (!litematica.isWithinSelectionRange(pos)) metrics.event(BEDROCK_DROP_SELECTION);
        else if (!BedrockTargetBlocks.isTargetBlock(level.getBlockState(pos))) metrics.event(BEDROCK_DROP_BLOCK);
        else return false;
        return true;
    }
}
