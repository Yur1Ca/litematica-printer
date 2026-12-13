package me.aleksilassila.litematica.printer.mixin.printer.litematica;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import fi.dy.masa.litematica.util.EasyPlaceUtils;
import me.aleksilassila.litematica.printer.integration.inventory.ManualEasyPlace;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The rewritten Easy Place path does not call WorldUtils.doEasyPlaceAction. */
@Mixin(value = EasyPlaceUtils.class, remap = false)
public class MixinEasyPlaceUtils {
    @ModifyExpressionValue(method = "handleEasyPlace", at = @At(value = "INVOKE",
            target = "Lfi/dy/masa/litematica/util/EntityUtils;getUsedHandForItem("
                    + "Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/InteractionHand;"))
    private static InteractionHand litematicaPrinter$matchingHand(InteractionHand hand, @Local(ordinal = 0) ItemStack stack) {
        return ManualEasyPlace.verifiedHand(hand, stack);
    }

    @Inject(method = "handleEasyPlace", at = @At(value = "INVOKE",
            target = "Lfi/dy/masa/litematica/util/InventoryUtils;schematicWorldPickBlock("
                    + "Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/core/BlockPos;"
                    + "Lnet/minecraft/world/level/Level;Lnet/minecraft/client/Minecraft;)V"),
            cancellable = true)
    private static void litematicaPrinter$restock(CallbackInfoReturnable<InteractionResult> cir,
                                                 @Local(ordinal = 0) ItemStack requiredStack,
                                                 @Local(ordinal = 0) BlockPos pos, @Local(ordinal = 0) BlockState expected) {
        // Use Easy Place's actual target material after its eligibility checks. Pending manual
        // requests stop the entire placement before native inventory selection or interaction.
        if (ManualEasyPlace.intercept(Minecraft.getInstance(), pos, expected, requiredStack, true)) {
            cir.setReturnValue(InteractionResult.FAIL);
        }
    }
}
