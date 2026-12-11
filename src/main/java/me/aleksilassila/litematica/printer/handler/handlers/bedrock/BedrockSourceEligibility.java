package me.aleksilassila.litematica.printer.handler.handlers.bedrock;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.utils.minecraft.PlayerUtils;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.List;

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

    boolean changed(LocalPlayer player) {
        return !this.sourceEyePosition.equals(player.getEyePosition())
                || this.sourceWorkRange != Configs.Core.WORK_RANGE.getIntegerValue()
                || this.sourceRangeShape != Configs.Core.ITERATOR_SHAPE.getOptionListValue()
                || this.sourceInteractionCheck != Configs.Core.CHECK_PLAYER_INTERACTION_RANGE.getBooleanValue()
                || Double.compare(this.sourceInteractionRange, this.currentInteractionRange()) != 0
                || this.sourceSideEnabled != Configs.Bedrock.BEDROCK_ALLOW_SIDE.getBooleanValue();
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
}
