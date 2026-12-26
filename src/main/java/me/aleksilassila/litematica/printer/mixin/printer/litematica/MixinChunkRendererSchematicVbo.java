package me.aleksilassila.litematica.printer.mixin.printer.litematica;

import com.llamalad7.mixinextras.sugar.Local;
//#if MC >= 260400
//$$ import fi.dy.masa.litematica.render.schematic.cache.ChunkCacheSchematic;
//#else
import fi.dy.masa.litematica.render.schematic.ChunkCacheSchematic;
//#endif
import fi.dy.masa.litematica.render.schematic.ChunkRendererSchematicVbo;
import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.handler.InventoryAvailabilityTracker;
import me.aleksilassila.litematica.printer.mixin_extension.InventoryAvailabilityRenderExtension;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Filters schematic blocks during mesh construction without binding to a version-specific signature. */
@Mixin(value = ChunkRendererSchematicVbo.class, remap = false)
public abstract class MixinChunkRendererSchematicVbo implements InventoryAvailabilityRenderExtension {
    @Shadow
    protected ChunkCacheSchematic schematicWorldView;

    @Shadow
    protected abstract void setNeedsUpdate(boolean immediate);

    @Unique
    private long litematicaPrinter$lastAvailabilityRevision = Long.MIN_VALUE;

    @Inject(method = "renderBlocksAndOverlay", at = @At("HEAD"), cancellable = true)
    private void litematicaPrinter$filterUnavailableBlock(CallbackInfo ci,
            @Local(argsOnly = true) BlockPos pos) {
        if (!Configs.Core.RENDER_ONLY_HOLDING_ITEMS.getBooleanValue()) {
            return;
        }

        BlockState stateSchematic = this.schematicWorldView.getBlockState(pos);
        if (!litematicaPrinter$isAvailable(stateSchematic, RuntimeAccess.get().inventoryAvailability())) {
            ci.cancel();
        }
    }

    @Unique
    private static boolean litematicaPrinter$isAvailable(BlockState state, InventoryAvailabilityTracker inventory) {
        if (state.is(Blocks.WATER) && state.getFluidState().isSource()) {
            return inventory.isAvailable(Items.WATER_BUCKET)
                    || Configs.Print.PRINT_ICE_FOR_WATER.getBooleanValue() && inventory.isAvailable(Items.ICE);
        }
        if (state.is(Blocks.LAVA) && state.getFluidState().isSource()) {
            return inventory.isAvailable(Items.LAVA_BUCKET);
        }
        return inventory.isAvailable(state.getBlock().asItem());
    }

    @Override
    public void litematica_printer$refreshInventoryAvailability() {
        long revision = RuntimeAccess.get().inventoryAvailability().availabilityRevision();
        if (revision != this.litematicaPrinter$lastAvailabilityRevision) {
            this.litematicaPrinter$lastAvailabilityRevision = revision;
            this.setNeedsUpdate(true);
        }
    }
}
