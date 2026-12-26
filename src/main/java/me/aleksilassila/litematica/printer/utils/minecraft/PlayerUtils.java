package me.aleksilassila.litematica.printer.utils.minecraft;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
//#if MC < 260400
import net.minecraft.tags.FluidTags;
//#endif
import net.minecraft.world.effect.MobEffectUtil;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.Objects;
import java.util.Optional;

public class PlayerUtils {
    public static Abilities getAbilities(LocalPlayer playerEntity) {
        return playerEntity.getAbilities();
    }

    public static double getPlayerBlockInteractionRange(double defaultRange) {
        LocalPlayer player = Minecraft.getInstance().player;
        return player != null ? player.blockInteractionRange() : defaultRange;
    }

    public static double getPlayerBlockInteractionRange() {
        var gameMode = Minecraft.getInstance().gameMode;
        boolean creative = gameMode != null && gameMode.getPlayerMode().isCreative();
        return getPlayerBlockInteractionRange(creative ? 5.0F : 4.5F);
    }

    public static boolean isWithinBlockInteractionRange(LocalPlayer player, BlockPos blockPos, double additionalRange) {
        double blockPosX = blockPos.getX();
        double blockPosY = blockPos.getY();
        double blockPosZ = blockPos.getZ();
        double eyePosX = player.getX();
        double eyePosZ = player.getZ();
        double eyePosY = player.getEyeY();
        double distance = getPlayerBlockInteractionRange(5) + additionalRange;
        double dx = Math.max(Math.max(blockPosX - eyePosX, eyePosX - (blockPosX + 1)), 0);
        double dy = Math.max(Math.max(blockPosY - eyePosY, eyePosY - (blockPosY + 1)), 0);
        double dz = Math.max(Math.max(blockPosZ - eyePosZ, eyePosZ - (blockPosZ + 1)), 0);
        return dx * dx + dy * dy + dz * dz < distance * distance;
    }

    // 球面（欧几里得距离）
    public static boolean isWithinWorkInteractedEuclideanRange(BlockPos blockPos, double range) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null || blockPos == null) return false;
        return player.getEyePosition().distanceToSqr(Vec3.atCenterOf(blockPos)) <= range * range;
    }

    // 八面体（曼哈顿距离）
    public static boolean isWithinWorkInteractedManhattanRange(BlockPos blockPos, double range) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null || blockPos == null) return false;
        BlockPos center = player.blockPosition();
        int dx = Math.abs(blockPos.getX() - center.getX());
        int dy = Math.abs(blockPos.getY() - center.getY());
        int dz = Math.abs(blockPos.getZ() - center.getZ());
        return dx + dy + dz <= range;
    }

    // 立方体（CUBE）：以玩家方块位置为中心
    public static boolean isWithinWorkInteractedCubeRange(BlockPos blockPos, double range) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null || blockPos == null) return false;
        BlockPos center = player.blockPosition();
        int dx = Math.abs(blockPos.getX() - center.getX());
        int dy = Math.abs(blockPos.getY() - center.getY());
        int dz = Math.abs(blockPos.getZ() - center.getZ());
        return dx <= range && dy <= range && dz <= range;
    }


    public static float getDestroyProgress(LocalPlayer player, BlockState state, ItemStack itemStack) {
        float hardness = state.getBlock().defaultDestroyTime();
        // The default-hardness path also serves instant-break checks in the bedrock workflow.
        return hardness == -1.0F ? 0.0F : miningSpeed(player).progressForHardness(state, itemStack, hardness);
    }

    /** Position-aware callers supply the live state's hardness, including custom blocks. */
    public static float getDestroyProgress(LocalPlayer player, BlockState state, ItemStack stack, float hardness) {
        return compareTools(player, state, hardness).progress(stack);
    }

    @FunctionalInterface
    public interface ToolComparison {
        float progress(ItemStack stack);
    }

    /** One synchronous comparison only. Re-sample after a hand change or a new dispatch. */
    public static ToolComparison compareTools(LocalPlayer player, BlockState state, float hardness) {
        if (hardness < 0.0F) return stack -> 0.0F;
        if (hardness == 0.0F) return stack -> 1.0F;
        var speed = miningSpeed(player);
        return stack -> speed.progressForHardness(state, stack, hardness);
    }

    public static float getDestroyProgress(LocalPlayer player, BlockState state, boolean mainHand) {
        return getDestroyProgress(player, state, mainHand ? player.getMainHandItem() : player.getOffhandItem());
    }

    public static float getDestroyProgress(LocalPlayer player, BlockState state) {
        return getDestroyProgress(player, state, true);
    }

    /**
     * 获取当前物品能够破坏指定方块的破坏速度.
     *
     * @param blockState 要破坏的方块状态
     * @param itemStack  使用工具/物品破坏方块
     * @return 应用附魔、状态效果及环境修正后的挖掘速度
     */
    public static float getBlockBreakingSpeed(LocalPlayer player, BlockState blockState, ItemStack itemStack) {
        return miningSpeed(player).apply(toolSpeed(blockState, itemStack));
    }

    private static float toolSpeed(BlockState blockState, ItemStack itemStack) {
        float f = itemStack.getDestroySpeed(blockState);
        if (f > 1.0F) {
            for (Holder<Enchantment> enchantment : itemStack.getEnchantments().keySet()) {
                Optional<ResourceKey<Enchantment>> enchantmentKey = enchantment.unwrapKey();
                if (enchantmentKey.isPresent()) {
                    if (enchantmentKey.get() == Enchantments.EFFICIENCY) {
                        int level = EnchantmentHelper.getItemEnchantmentLevel(enchantment, itemStack);
                        if (level > 0 && !itemStack.isEmpty()) {
                            f += (float) (level * level + 1);
                        }
                    }
                }
            }
        }
        return f;
    }

    public static float miningFatigueMultiplier(int amplifier) {
        //#if MC >= 260300
        //$$ return (float) Math.pow(0.3, amplifier + 1);
        //#else
        return switch (amplifier) {
            case 0 -> 0.3F;
            case 1 -> 0.09F;
            case 2 -> 0.0027F;
            default -> 8.1E-4F;
        };
        //#endif
    }

    private static MiningSpeed miningSpeed(LocalPlayer player) {
        float haste = MobEffectUtil.hasDigSpeed(player)
                ? 1.0F + (MobEffectUtil.getDigSpeedAmplification(player) + 1) * 0.2F : 1.0F;
        float fatigue = 1.0F;
        if (player.hasEffect(MobEffects.MINING_FATIGUE)) {
            int amplifier = Objects.requireNonNull(player.getEffect(MobEffects.MINING_FATIGUE)).getAmplifier();
            fatigue = miningFatigueMultiplier(amplifier);
        }
        float speed = (float) player.getAttributeValue(Attributes.BLOCK_BREAK_SPEED);
        float submerged = 1.0F;
        //#if MC >= 260400
        //$$ if (player.isUnderWater()) {
        //#else
        if (player.isEyeInFluid(FluidTags.WATER)) {
        //#endif
            AttributeInstance submergedMiningSpeed = player.getAttribute(Attributes.SUBMERGED_MINING_SPEED);
            if (submergedMiningSpeed != null) submerged = (float) submergedMiningSpeed.getValue();
        }
        return new MiningSpeed(haste, fatigue, speed, submerged, player.onGround());
    }

    private record MiningSpeed(float haste, float fatigue, float speed, float submerged, boolean onGround) {
        private float apply(float base) {
            // Keep the original float operation order at instant-break thresholds.
            float result = base * haste * fatigue * speed * submerged;
            return onGround ? result : result / 5.0F;
        }

        private float progressForHardness(BlockState state, ItemStack stack, float hardness) {
            int divisor = (!state.requiresCorrectToolForDrops() || stack.isCorrectToolForDrops(state)) ? 30 : 100;
            return apply(toolSpeed(state, stack)) / hardness / (float) divisor;
        }
    }
}
