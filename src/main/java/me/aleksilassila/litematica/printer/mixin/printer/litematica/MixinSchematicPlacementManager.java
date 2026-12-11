package me.aleksilassila.litematica.printer.mixin.printer.litematica;

import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacementManager;
import me.aleksilassila.litematica.printer.handler.SchematicProgressTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = SchematicPlacementManager.class, remap = false)
public abstract class MixinSchematicPlacementManager {
    @Inject(method = {
            "onPlacementModified",
            "markChunksForRebuild(Lfi/dy/masa/litematica/schematic/placement/SchematicPlacement;)V"
    }, at = @At("RETURN"))
    private void invalidateProgressPlacement(SchematicPlacement placement, CallbackInfo ci) {
        SchematicProgressTracker.INSTANCE.placementChanged(placement);
    }
}
