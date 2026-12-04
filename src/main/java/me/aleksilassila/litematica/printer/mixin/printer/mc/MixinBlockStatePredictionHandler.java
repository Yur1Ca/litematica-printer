package me.aleksilassila.litematica.printer.mixin.printer.mc;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.prediction.BlockStatePredictionHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(BlockStatePredictionHandler.class)
public abstract class MixinBlockStatePredictionHandler {
    @Unique private int litematica_printer$predictionSequence;

    @ModifyExpressionValue(method = "endPredictionsUpTo", at = @At(value = "FIELD", target =
            "Lnet/minecraft/client/multiplayer/prediction/BlockStatePredictionHandler$ServerVerifiedState;sequence:I"))
    private int capturePredictionSequence(int sequence) {
        // The ACK is cumulative. Only the entry's own sequence identifies the placement.
        this.litematica_printer$predictionSequence = sequence;
        return sequence;
    }

    @WrapOperation(method = "endPredictionsUpTo", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/multiplayer/ClientLevel;syncBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/phys/Vec3;)V"))
    private void reconcilePlacement(ClientLevel level, BlockPos pos, BlockState state, Vec3 playerPosition,
                                    Operation<Void> original) {
        int sequence = this.litematica_printer$predictionSequence;
        original.call(level, pos, state, playerPosition);
        var runtime = RuntimeAccess.currentOrNull();
        if (runtime != null && Minecraft.getInstance().level == level) {
            runtime.hudStats().reconcilePrintPrediction(pos, sequence, state);
            runtime.modules().print().reconcilePlacementPrediction(level, pos, sequence, state);
        }
    }
}
