package me.aleksilassila.litematica.printer.printer.action;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.printer.SchematicBlockContext;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.DebugStickState;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;

/** One authorized vanilla right-click; never edits a block client-side or sends a command. */
public final class IronTrapdoorDebugAction extends ClickAction {
    private static final int MAX_TRACKED = 1024;
    private static final int MAX_UNCHANGED_ATTEMPTS = 3;
    private static final long RETRY_BACKOFF = 200L;
    private static final Map<ClientLevel, LinkedHashMap<BlockPos, Attempt>> attempts = new WeakHashMap<>();
    private record Attempt(BlockState before, BlockState goal, int count, long lastTick) {}

    private final Property<?> property;
    private final BlockState before;
    private final BlockState goal;

    public IronTrapdoorDebugAction(Property<?> property, BlockState before, BlockState goal) {
        this.property = property;
        this.before = before;
        this.goal = goal;
        setItem(Items.DEBUG_STICK);
        setRequiredCreativeStack(stackFor(property));
        setRequiredStackPredicate(stack -> selects(stack, property));
        setSides(Direction.UP);
        setCooldownTicksOverride(4);
    }

    public static boolean allowed(@Nullable LocalPlayer player) {
        return Configs.Print.PRINT_IRON_TRAPDOOR_DEBUG_STICK.getBooleanValue()
                && player != null && player.getAbilities().instabuild && player.canUseGameMasterBlocks();
    }

    public static boolean inReach(SchematicBlockContext context) {
        var player = context.client.player;
        return player != null && context.client.level == context.level
                && player.isWithinBlockInteractionRange(context.blockPos, 0)
                && context.level.hasChunk(context.blockPos.getX() >> 4, context.blockPos.getZ() >> 4);
    }

    public static @Nullable Property<?> nextProperty(BlockState goal, BlockState current) {
        if (!goal.is(Blocks.IRON_TRAPDOOR) || !current.is(Blocks.IRON_TRAPDOOR)) return null;
        if (goal.getValue(TrapDoorBlock.FACING) != current.getValue(TrapDoorBlock.FACING)) return TrapDoorBlock.FACING;
        if (goal.getValue(TrapDoorBlock.HALF) != current.getValue(TrapDoorBlock.HALF)) return TrapDoorBlock.HALF;
        // Never synthesize power or water, and do not fight a powered trapdoor.
        if (!current.getValue(BlockStateProperties.POWERED)
                && !goal.getValue(BlockStateProperties.POWERED)
                && goal.getValue(BlockStateProperties.OPEN) != current.getValue(BlockStateProperties.OPEN)) {
            return BlockStateProperties.OPEN;
        }
        return null;
    }

    public static ItemStack stackFor(Property<?> property) {
        if (property != TrapDoorBlock.FACING && property != TrapDoorBlock.HALF
                && property != BlockStateProperties.OPEN) throw new IllegalArgumentException("Unsupported property");
        ItemStack stack = new ItemStack(Items.DEBUG_STICK);
        stack.set(DataComponents.DEBUG_STICK_STATE,
                DebugStickState.EMPTY.withProperty(BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.IRON_TRAPDOOR), property));
        return stack;
    }

    public static boolean selects(ItemStack stack, Property<?> property) {
        if (!stack.is(Items.DEBUG_STICK)) return false;
        DebugStickState selected = stack.get(DataComponents.DEBUG_STICK_STATE);
        return selected != null && property == selected.properties().get(BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.IRON_TRAPDOOR));
    }

    public BlockState expectedStep() {
        return before.cycle(property);
    }

    public boolean canSend(SchematicBlockContext context) {
        return canPrepare(context) && selects(context.client.player.getMainHandItem(), property);
    }

    public boolean canPrepare(SchematicBlockContext context) {
        return allowed(context.client.player) && inReach(context)
                && context.schematic.getBlockState(context.blockPos).equals(goal)
                && context.level.getBlockState(context.blockPos).equals(before)
                && nextProperty(goal, before) == property
                && retryAllowed(context);
    }

    public static boolean retryAllowed(SchematicBlockContext context) {
        var world = attempts.get(context.level);
        if (world == null) return true;
        Attempt last = world.get(context.blockPos);
        return last == null || !last.before.equals(context.currentState) || !last.goal.equals(context.requiredState)
                || last.count < MAX_UNCHANGED_ATTEMPTS || context.level.getGameTime() - last.lastTick >= RETRY_BACKOFF;
    }

    public void recordSent(SchematicBlockContext context) {
        var world = attempts.computeIfAbsent(context.level, ignored -> new LinkedHashMap<>());
        Attempt last = world.remove(context.blockPos);
        long now = context.level.getGameTime();
        int count = last != null && last.before.equals(before) && last.goal.equals(goal)
                && now - last.lastTick < RETRY_BACKOFF ? last.count + 1 : 1;
        world.put(context.blockPos.immutable(), new Attempt(before, goal, count, now));
        if (world.size() > MAX_TRACKED) world.remove(world.keySet().iterator().next());
    }
}
