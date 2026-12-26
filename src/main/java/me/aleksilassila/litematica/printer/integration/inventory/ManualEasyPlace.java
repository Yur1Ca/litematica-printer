package me.aleksilassila.litematica.printer.integration.inventory;

import me.aleksilassila.litematica.printer.PrinterDebug;
import fi.dy.masa.litematica.config.Configs;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.tool.ToolMode;
import fi.dy.masa.litematica.util.EasyPlaceUtils;
import fi.dy.masa.litematica.util.RayTraceUtils;
import fi.dy.masa.litematica.util.WorldUtils;
import fi.dy.masa.litematica.world.SchematicWorldHandler;
import fi.dy.masa.litematica.world.WorldSchematic;
import java.util.function.Supplier;
import me.aleksilassila.litematica.printer.mixin.printer.litematica.EasyPlaceUtilsAccessor;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.mods.ModLoadUtils;
import me.aleksilassila.litematica.printer.utils.mods.QuickCraftUtils;
import me.aleksilassila.litematica.printer.utils.mods.QuickShulkerBridge;
import me.aleksilassila.litematica.printer.utils.mods.TakeItOutUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** Remembers one physical Easy Place click until its own material request delivers. Client thread only. */
public final class ManualEasyPlace {
    private static final boolean LEGACY_HEAD = ModLoadUtils.isLoadMod("takeitout") || ModLoadUtils.isLoadMod("quickcraft");
    private static boolean userInput;
    private static boolean mayObserveNativeRequest;
    private static Target nativeCandidate;
    private static Target pending;
    private static Target replay;
    private static Target held;

    private ManualEasyPlace() {}

    public static boolean requiresLegacyHead() { return LEGACY_HEAD; }

    public static <T> T withInput(Supplier<T> action) {
        if (userInput) return action.get();
        userInput = true;
        try {
            mayObserveNativeRequest = TakeItOutUtils.isLoaded() && TakeItOutUtils.getAwaitingStack().isEmpty();
            T result = action.get();
            if (nativeCandidate != null && pending == null) {
                var marker = TakeItOutUtils.getAwaitingStack();
                if (ItemStack.isSameItemSameComponents(marker, nativeCandidate.stack)) {
                    nativeCandidate.nativeRequest = marker;
                    pending = nativeCandidate;
                }
            }
            return result;
        } finally {
            nativeCandidate = null;
            mayObserveNativeRequest = false;
            userInput = false;
        }
    }

    public static void cancel() {
        nativeCandidate = null;
        pending = null;
        held = null;
    }

    public static boolean waiting() { return pending != null || held != null; }

    public static void releaseUse() { held = null; }

    /** Called after the native placement checks and before native picking or interaction. */
    public static boolean intercept(Minecraft client, BlockPos pos, BlockState expected, ItemStack stack, boolean modern) {
        if (replay != null) return !replay.matches(client, pos, expected, stack, modern);
        if (held != null && held.matches(client, pos, expected, stack, modern)) return true;
        if (pending != null) {
            if (pending.matches(client, pos, expected, stack, modern)) return true;
            if (userInput) cancel();
        }
        if (!QuickShulkerBridge.handleEasyPlacePickBlock(client.player, stack)) {
            var player = client.player;
            if (player == null || player.getAbilities().instabuild || player.isSpectator()) return false;
            // TIO's legacy HEAD fallback can request by item ID. A different pattern is not a substitute.
            if (!stack.getComponentsPatch().isEmpty()) return InventoryUtils.findLooseSlot(player, stack) < 0;
            if (!modern && mayObserveNativeRequest && pending == null && !stack.isEmpty()) {
                var schematic = SchematicWorldHandler.getSchematicWorld();
                if (schematic != null) nativeCandidate = new Target(client, schematic, pos, expected, stack, false, 0);
            }
            return false;
        }
        if (userInput && pending == null) {
            var requests = RuntimeAccess.get().materialRequests();
            long token = requests.activePickToken(stack);
            var schematic = SchematicWorldHandler.getSchematicWorld();
            if (token != 0 && schematic != null) pending = new Target(client, schematic, pos, expected, stack, modern, token);
        }
        return true;
    }

    public static void tick(Minecraft client) {
        if (!waiting()) return;
        if (held != null && (!held.inScope(client) || !useHeld(client))) held = null;
        Target target = pending;
        if (target == null) return;
        if (!target.inScope(client) || target.camera != camera(client, target.modern)
                || target.viewChanged() && !target.aimedAt(client)) {
            if (PrinterDebug.EASY_PLACE_CANCEL.sample()) PrinterDebug.log("easy_place stopped reason=target_changed pos={}", target.pos);
            cancel();
            return;
        }
        boolean nativePick = target.nativeRequest != null;
        if (nativePick) {
            var marker = TakeItOutUtils.getAwaitingStack();
            if (marker == target.nativeRequest) return;
            // TIO clears a successful pickup after the received stack is present in the inventory.
            if (!marker.isEmpty() || InventoryUtils.findLooseSlot(client.player, target.stack) < 0) {
                retire(client, target);
                return;
            }
        } else {
            var requests = RuntimeAccess.get().materialRequests();
            if (requests.activeToken() == target.token) return;
            if (!requests.wasPickDelivered(target.token)) {
                if (PrinterDebug.EASY_PLACE_CANCEL.sample()) PrinterDebug.log("easy_place stopped reason=undelivered token={} pos={}", target.token, target.pos);
                retire(client, target);
                return;
            }
        }
        // A provider may confirm inventory while its window or hand lease is still closing.
        if (client.player.containerMenu != client.player.inventoryMenu || QuickShulkerBridge.inventoryOperationPending()
                || EasyPlaceUtilsAccessor.callEasyPlaceIsTooFast()) return;
        retire(client, target);
        boolean hasMaterial = nativePick || (QuickShulkerBridge.requiresExactPick(target.stack)
                ? InventoryUtils.findLooseSlot(client.player, target.stack) >= 0
                : InventoryUtils.playerHasItemInInventory(client.player, target.stack.getItem()));
        if (!hasMaterial
                || target.schematic.getBlockState(target.pos) != target.expected) return;
        // QuickCraft may intercept the legacy wrapper before doEasyPlaceAction; validate its ray first.
        if (!target.modern && LEGACY_HEAD && !target.aimedAt(client)) return;
        if (PrinterDebug.EASY_PLACE.sample()) PrinterDebug.log("easy_place replay pos={} item={} nativeTio={} token={}",
                target.pos, target.stack.getItem(), nativePick, target.token);
        replay = target;
        try {
            if (target.modern) EasyPlaceUtils.handleEasyPlaceWithMessage();
            else replayLegacy(client);
        } finally {
            replay = null;
        }
    }

    // When EASY_PLACE_POST_REWRITE is off, replay through the same legacy hooks as the original click.
    @SuppressWarnings("deprecation")
    private static void replayLegacy(Minecraft client) {
        WorldUtils.handleEasyPlace(client);
    }

    /** Litematica's hand selector compares item type only, even for patterned build items. */
    public static InteractionHand verifiedHand(InteractionHand hand, ItemStack required) {
        if (!QuickShulkerBridge.requiresExactPick(required)) return hand;
        var player = Minecraft.getInstance().player;
        if (player.getAbilities().instabuild || hand != null && ItemStack.isSameItemSameComponents(player.getItemInHand(hand), required)) return hand;
        return ItemStack.isSameItemSameComponents(player.getOffhandItem(), required) ? InteractionHand.OFF_HAND : null;
    }

    private static void retire(Minecraft client, Target target) {
        pending = null;
        held = useHeld(client) ? target : null;
    }

    private static boolean useHeld(Minecraft client) {
        return client.options.keyUse.isDown()
                || fi.dy.masa.litematica.config.Hotkeys.EASY_PLACE_ACTIVATION.getKeybind().isKeybindHeld();
    }

    private static Entity camera(Minecraft client, boolean modern) {
        if (!modern) return QuickCraftUtils.easyPlaceTraceEntity(client);
        Entity camera = Configs.Generic.EASY_PLACE_FIRST.getBooleanValue() ? client.getCameraEntity() : client.player;
        return camera != null ? camera : client.player;
    }

    private static final class Target {
        final LocalPlayer player;
        final ClientLevel level;
        final WorldSchematic schematic;
        final BlockPos pos;
        final BlockState expected;
        final ItemStack stack;
        final boolean modern;
        final long token;
        final Entity camera;
        ItemStack nativeRequest;
        Vec3 eye;
        float yaw;
        float pitch;

        Target(Minecraft client, WorldSchematic schematic, BlockPos pos, BlockState expected,
               ItemStack stack, boolean modern, long token) {
            this.player = client.player;
            this.level = client.level;
            this.schematic = schematic;
            this.pos = pos.immutable();
            this.expected = expected;
            this.stack = stack.copy();
            this.modern = modern;
            this.token = token;
            this.camera = camera(client, modern);
            viewChanged();
        }

        boolean matches(Minecraft client, BlockPos pos, BlockState expected, ItemStack stack, boolean modern) {
            return this.player == client.player && this.level == client.level && this.modern == modern
                    && this.pos.equals(pos) && this.expected == expected && ItemStack.isSameItemSameComponents(this.stack, stack);
        }

        boolean inScope(Minecraft client) {
            return client.player == player && client.level == level && !player.isSpectator() && !player.getAbilities().instabuild
                    //#if MC > 260100
                    //$$ && client.gui.screen() == null
                    //#else
                    && client.screen == null
                    //#endif
                    && Configs.Generic.EASY_PLACE_MODE.getBooleanValue()
                    && Configs.Generic.EASY_PLACE_POST_REWRITE.getBooleanValue() == modern
                    && DataManager.getToolMode() != ToolMode.REBUILD && SchematicWorldHandler.getSchematicWorld() == schematic;
        }

        boolean viewChanged() {
            Vec3 next = camera.getEyePosition();
            boolean changed = !next.equals(eye) || yaw != camera.getYRot() || pitch != camera.getXRot();
            eye = next;
            yaw = camera.getYRot();
            pitch = camera.getXRot();
            return changed;
        }

        boolean aimedAt(Minecraft client) {
            double reach = modern ? EasyPlaceUtils.getValidBlockRange(client) : WorldUtils.getValidBlockRange(client);
            boolean first = Configs.Generic.EASY_PLACE_FIRST.getBooleanValue();
            var trace = first ? RayTraceUtils.getGenericTrace(level, camera, reach, true,
                    Configs.InfoOverlays.INFO_OVERLAYS_TARGET_FLUIDS.getBooleanValue(), false)
                    : RayTraceUtils.getFurthestSchematicWorldTraceBeforeVanilla(level, camera, reach);
            if (modern) {
                var hit = EasyPlaceUtilsAccessor.callGetTargetPosition(trace);
                return hit != null && pos.equals(hit.getBlockPos());
            }
            return trace != null && trace.getHitType() == RayTraceUtils.RayTraceWrapper.HitType.SCHEMATIC_BLOCK
                    && pos.equals(trace.getBlockHitResult().getBlockPos());
        }
    }
}
