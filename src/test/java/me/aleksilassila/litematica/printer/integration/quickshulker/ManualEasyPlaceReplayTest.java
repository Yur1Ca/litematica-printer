//#if MC == 260100
package me.aleksilassila.litematica.printer.integration.quickshulker;

import fi.dy.masa.litematica.config.Configs;
import fi.dy.masa.litematica.util.RayTraceUtils.RayTraceWrapper;
import fi.dy.masa.litematica.world.WorldSchematic;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

import static me.aleksilassila.litematica.printer.integration.quickshulker.CancelledSwapLifecycleTest.set;
import static me.aleksilassila.litematica.printer.integration.quickshulker.QuickShulkerPacketContractTest.allocate;
import static org.junit.jupiter.api.Assertions.*;

public class ManualEasyPlaceReplayTest {
    private static final String OWNER = "me.aleksilassila.litematica.printer.integration.inventory.ManualEasyPlace";
    private static final BlockPos TARGET = new BlockPos(1, 64, 2);
    private static BlockState state;
    private static Fixture active;

    @BeforeAll static void bootstrap() throws Exception {
        CancelledSwapLifecycleTest.bootstrap();
        state = Blocks.STONE.defaultBlockState();
    }

    private static class Fixture extends ManualPickBlockLifecycleTest.Fixture {
        final LegacyEasyPlaceTargetTest.Schematic schematic = allocate(LegacyEasyPlaceTargetTest.Schematic.class);
        final Class<?> hooks = new Loader().loadClass(OWNER);
        final Method intercept = hooks.getMethod("intercept", Minecraft.class, BlockPos.class, BlockState.class, ItemStack.class, boolean.class);
        final boolean oldEasy;
        final boolean oldRewrite;
        final boolean modern;
        BlockPos nativeTarget = TARGET;
        int nativeAttempts;
        int placements;
        boolean held;
        boolean nativeTakeItOut;
        ItemStack awaitingStack = ItemStack.EMPTY;

        Fixture(boolean modern) throws Exception {
            active = this;
            this.modern = modern;
            schematic.states = new HashMap<>();
            schematic.states.put(TARGET, state);
            set(player, Entity.class, "position", Vec3.ZERO);
            set(player, Entity.class, "level", client.level);
            var camera = allocate(net.minecraft.client.Camera.class);
            var renderer = allocate(net.minecraft.client.renderer.GameRenderer.class);
            set(camera, net.minecraft.client.Camera.class, "entity", player);
            set(renderer, net.minecraft.client.renderer.GameRenderer.class, "mainCamera", camera);
            set(client, Minecraft.class, "gameRenderer", renderer);
            set(client, Minecraft.class, "gameDirectory", new java.io.File("build"));
            oldEasy = Configs.Generic.EASY_PLACE_MODE.getBooleanValue();
            oldRewrite = Configs.Generic.EASY_PLACE_POST_REWRITE.getBooleanValue();
            Configs.Generic.EASY_PLACE_MODE.setBooleanValue(true);
            Configs.Generic.EASY_PLACE_POST_REWRITE.setBooleanValue(modern);
        }

        boolean click() throws Exception {
            return (boolean) hooks.getMethod("withInput", Supplier.class).invoke(null, (Supplier<Boolean>) () -> gate(TARGET));
        }

        boolean nativeClick(ItemStack marker) throws Exception {
            return (boolean) hooks.getMethod("withInput", Supplier.class).invoke(null, (Supplier<Boolean>) () -> {
                if (gate(TARGET)) return true;
                awaitingStack = marker;
                return false;
            });
        }

        boolean gate(BlockPos pos) {
            try {
                return (boolean) intercept.invoke(null, client, pos, state, new ItemStack(Items.STONE), modern);
            } catch (ReflectiveOperationException ex) { throw new AssertionError(ex); }
        }

        void clientTick() throws Exception { hooks.getMethod("tick", Minecraft.class).invoke(null, client); }

        void arrive() {
            player.inventory.setItem(2, new ItemStack(Items.STONE, 8));
            coordinator.tick();
        }

        @Override public void close() throws Exception {
            Configs.Generic.EASY_PLACE_MODE.setBooleanValue(oldEasy);
            Configs.Generic.EASY_PLACE_POST_REWRITE.setBooleanValue(oldRewrite);
            active = null;
            super.close();
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void releasedClickReplaysOnceAfterReceiptWithoutANewInput(boolean modern) throws Exception {
        try (var f = new Fixture(modern)) {
            assertTrue(f.click());
            f.hooks.getMethod("releaseUse").invoke(null);
            for (int i = 0; i < 15; i++) {
                f.coordinator.tick();
                f.clientTick();
                assertEquals(0, f.nativeAttempts);
            }
            f.arrive();
            f.clientTick();
            f.clientTick();
            assertEquals(1, f.placements);
            assertEquals(1, f.nativeAttempts);
            assertEquals(List.of(Items.STONE), f.external.sent);
        }
    }

    @Test void heldClickSharesOneRequestAndCannotPlaceTwiceBeforeRelease() throws Exception {
        try (var f = new Fixture(true)) {
            f.held = true;
            assertTrue(f.click());
            for (int i = 0; i < 20; i++) assertTrue(f.gate(TARGET));
            f.arrive();
            assertTrue(f.gate(TARGET), "The regular held callback may arrive before the end-of-tick replay");
            f.clientTick();
            assertTrue(f.gate(TARGET));
            f.clientTick();
            assertEquals(List.of(Items.STONE), f.external.sent);
            assertEquals(1, f.nativeAttempts);
            assertEquals(1, f.placements);
            f.hooks.getMethod("releaseUse").invoke(null);
            assertFalse(f.gate(TARGET));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void nativeDeliveryReplaysOnePhysicalClick(boolean held) throws Exception {
        try (var f = new Fixture(false)) {
            f.useUnavailableProviders();
            f.nativeTakeItOut = true;
            f.held = held;
            assertFalse(f.nativeClick(new ItemStack(Items.STONE)));
            if (!held) f.hooks.getMethod("releaseUse").invoke(null);
            f.clientTick();
            assertEquals(0, f.placements);

            f.arrive();
            // The native slot hook clears its marker after applying the received stack.
            f.awaitingStack = ItemStack.EMPTY;
            if (held) assertTrue(f.gate(TARGET), "The native held callback cannot place ahead of replay");
            f.clientTick();
            if (held) assertTrue(f.gate(TARGET), "The next held callback cannot place a second time");
            f.clientTick();
            assertEquals(1, f.placements);
            assertEquals(1, f.nativeAttempts);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"existing", "different", "components", "received_components", "no_request",
            "replaced", "cancel", "screen", "turn", "failed"})
    void unrelatedOrCancelledNativeDeliveryCannotReplay(String change) throws Exception {
        try (var f = new Fixture(false)) {
            f.useUnavailableProviders();
            f.nativeTakeItOut = true;
            var nativeRequest = new ItemStack(Items.STONE);
            switch (change) {
                case "existing" -> f.awaitingStack = new ItemStack(Items.STONE);
                case "different" -> nativeRequest = new ItemStack(Items.DIRT);
                case "components" -> nativeRequest.set(DataComponents.CUSTOM_NAME, Component.literal("Other stone"));
                case "no_request" -> nativeRequest = ItemStack.EMPTY;
            }
            assertFalse(f.nativeClick(nativeRequest));
            switch (change) {
                case "replaced" -> {
                    f.awaitingStack = new ItemStack(Items.STONE);
                    f.clientTick();
                }
                case "cancel" -> f.hooks.getMethod("cancel").invoke(null);
                case "screen" -> f.client.screen = allocate(PauseScreen.class);
                case "turn" -> f.player.setYRot(90);
            }
            f.awaitingStack = ItemStack.EMPTY;
            if (change.equals("failed")) f.clientTick();
            if (change.equals("received_components")) {
                var altered = new ItemStack(Items.STONE, 8);
                altered.set(DataComponents.CUSTOM_NAME, Component.literal("Other stone"));
                f.player.inventory.setItem(2, altered);
            } else { f.arrive(); }
            f.clientTick();
            assertEquals(0, f.placements);
            assertFalse((boolean) f.hooks.getMethod("waiting").invoke(null));
        }
    }

    @ParameterizedTest @ValueSource(strings = {"turn", "new_native_target", "new_state", "input", "menu", "world", "failed", "renamed"})
    void staleOrFailedClickCannotPlaceAfterArrival(String change) throws Exception {
        try (var f = new Fixture(true)) {
            assertTrue(f.click());
            switch (change) {
                case "turn" -> f.player.setYRot(90);
                case "new_native_target" -> f.nativeTarget = TARGET.east();
                case "new_state" -> f.schematic.states.put(TARGET, Blocks.DIRT.defaultBlockState());
                case "input" -> f.hooks.getMethod("cancel").invoke(null);
                case "menu" -> f.client.screen = allocate(PauseScreen.class);
                case "world" -> f.client.level = null;
                case "failed" -> f.coordinator.reset();
            }
            if (!change.equals("failed")) f.arrive();
            if (change.equals("renamed")) {
                f.player.inventory.getItem(2).set(DataComponents.CUSTOM_NAME, Component.literal("keep"));
            }
            f.clientTick();
            assertEquals(0, f.placements);
            assertEquals(List.of(Items.STONE), f.external.sent);
            assertFalse((boolean) f.hooks.getMethod("waiting").invoke(null));
        }
    }

    @Test void exactMaterialCannotFallThroughToATypeOnlyRestockOrUseTheWrongHand() throws Exception {
        try (var f = new Fixture(false)) {
            f.useUnavailableProviders();
            var exact = new ItemStack(Items.WHITE_BANNER);
            exact.set(DataComponents.CUSTOM_NAME, Component.literal("required"));
            f.player.inventory.setItem(0, new ItemStack(Items.WHITE_BANNER));
            assertEquals(true, f.intercept.invoke(null, f.client, TARGET, state, exact, false));
            var verify = f.hooks.getMethod("verifiedHand", InteractionHand.class, ItemStack.class);
            assertNull(verify.invoke(null, InteractionHand.MAIN_HAND, exact));
            var equipment = (net.minecraft.world.entity.EntityEquipment) CancelledSwapLifecycleTest.get(f.player,
                    net.minecraft.world.entity.LivingEntity.class, "equipment");
            equipment.set(net.minecraft.world.entity.EquipmentSlot.OFFHAND, exact.copy());
            assertTrue(ItemStack.isSameItemSameComponents(f.player.getOffhandItem(), exact));
            assertFalse((boolean) f.intercept.invoke(null, f.client, TARGET, state, exact, false));
            assertSame(InteractionHand.OFF_HAND, verify.invoke(null, InteractionHand.MAIN_HAND, exact));
        }
    }

    /** Replace the native ray/placement and physical mouse only. The request, receipt and replay gate are real. */
    public static final class Native {
        public static WorldSchematic getSchematicWorld() { return active.schematic; }
        public static boolean useHeld(Minecraft client) { return active.held; }
        public static boolean isLoaded() { return active.nativeTakeItOut; }
        public static ItemStack getAwaitingStack() { return active.awaitingStack; }
        public static boolean callEasyPlaceIsTooFast() { return false; }
        public static double getValidBlockRange(Minecraft client) { return 5; }
        public static RayTraceWrapper getGenericTrace(Level level, Entity camera, double reach, boolean range, boolean fluids, boolean visible) { return null; }
        public static RayTraceWrapper getFurthestSchematicWorldTraceBeforeVanilla(Level level, Entity camera, double reach) { return null; }
        public static BlockHitResult callGetTargetPosition(RayTraceWrapper ray) { return null; }
        public static boolean handleEasyPlace(Minecraft client) { return handleEasyPlaceWithMessage(); }
        public static boolean handleEasyPlaceWithMessage() {
            active.nativeAttempts++;
            if (!active.gate(active.nativeTarget)) active.placements++;
            return true;
        }
    }

    private static class Loader extends ClassLoader {
        Loader() { super(ManualEasyPlaceReplayTest.class.getClassLoader()); }
        @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.equals(OWNER) && !name.startsWith(OWNER + "$")) return super.loadClass(name, resolve);
            var known = findLoadedClass(name);
            if (known != null) return known;
            try (var in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                var node = new ClassNode();
                new ClassReader(in).accept(node, 0);
                for (var method : node.methods) for (var instruction : method.instructions) {
                    if (instruction instanceof MethodInsnNode call && (call.owner.endsWith("/TakeItOutUtils")
                            || List.of("getSchematicWorld", "useHeld", "callEasyPlaceIsTooFast", "getValidBlockRange", "getGenericTrace",
                                    "getFurthestSchematicWorldTraceBeforeVanilla", "callGetTargetPosition", "handleEasyPlaceWithMessage",
                                    "handleEasyPlace").contains(call.name))) {
                        call.owner = Type.getInternalName(Native.class);
                        call.itf = false;
                    }
                }
                var writer = new ClassWriter(0);
                node.accept(writer);
                var bytes = writer.toByteArray();
                var type = defineClass(name, bytes, 0, bytes.length);
                if (resolve) resolveClass(type);
                return type;
            } catch (java.io.IOException ex) { throw new ClassNotFoundException(name, ex); }
        }
    }
}
//#endif
