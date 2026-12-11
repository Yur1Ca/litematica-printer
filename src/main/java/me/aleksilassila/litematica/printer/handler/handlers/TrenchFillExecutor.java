package me.aleksilassila.litematica.printer.handler.handlers;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.core.action.ResourceLease;
import me.aleksilassila.litematica.printer.handler.HudStatsManager;
import me.aleksilassila.litematica.printer.handler.HudStatus;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialRequest;
import me.aleksilassila.litematica.printer.integration.inventory.MaterialReservation;
import me.aleksilassila.litematica.printer.interfaces.Implementation;
import me.aleksilassila.litematica.printer.printer.PlayerLook;
import me.aleksilassila.litematica.printer.printer.PrinterUtils;
import me.aleksilassila.litematica.printer.printer.action.ActionPort;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import me.aleksilassila.litematica.printer.utils.InventoryUtils;
import me.aleksilassila.litematica.printer.utils.RegistryFilterResolver;
import me.aleksilassila.litematica.printer.utils.minecraft.BlockUtils;
import me.aleksilassila.litematica.printer.utils.minecraft.PlayerUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Places trench fill only after checking support reach, hand ownership and material availability. */
final class TrenchFillExecutor {
    private static final Direction[] TRENCH_SUPPORT_ORDER = {
            Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP
    };

    private TrenchFillExecutor() {}

    static void refreshTrenchFillMaterials(MineHandler mine) {
        List<String> filters = Configs.Mine.MINE_TRENCH_FILL_BLOCK_LIST.getStrings();
        if (!filters.equals(mine.trenchFillFilters)) {
            mine.trenchFillFilters = new ArrayList<>(filters);
            mine.trenchFillItems = RegistryFilterResolver.resolveItems(filters).stream()
                    .filter(item -> item instanceof BlockItem)
                    .distinct()
                    .toArray(Item[]::new);
        }
    }

    static boolean canSendTrenchFill(MineHandler mine, long now) {
        return !mine.trenchFillStopped && mine.trenchFill.canSend(now,
                Configs.Placement.PLACE_INTERVAL.getIntegerValue(), Configs.Placement.PLACE_BLOCKS_PER_TICK.getIntegerValue());
    }

    static boolean trenchHandBusy(MineHandler mine) {
        return mine.player().containerMenu != mine.player().inventoryMenu
                || mine.actionBroker().isWaitingForLook()
                || mine.actionBroker().isResourceHeld(ResourceLease.INVENTORY)
                || mine.actionBroker().isResourceHeld(ResourceLease.CONTAINER)
                || RuntimeAccess.get().inventorySwitchGuard().isWaiting();
    }

    static void executeTrenchFill(MineHandler mine, BlockPos pos, AtomicReference<Boolean> skipIteration) {
        if (mine.level() == null || mine.player() == null || !TrenchDiscovery.isWithinTrenchScope(mine, pos)
                || !mine.isFluid(mine.level().getBlockState(pos))) {
            mine.trenchFill.removeFillTarget(pos);
            return;
        }
        if (!mine.canReachTrenchTarget(pos)) return;
        long now = mine.level().getGameTime();
        if (!canSendTrenchFill(mine, now)) {
            skipIteration.set(true);
            return;
        }
        if (mine.player().containerMenu != mine.player().inventoryMenu) {
            waitForTrenchMaterialSync(mine, pos, now, skipIteration);
            return;
        }
        refreshTrenchFillMaterials(mine);
        if (mine.trenchFillItems.length == 0) {
            mine.hudStats().recordStatus(HudStatsManager.Mode.MINE,
                    mine.trenchFillFilters.isEmpty() ? HudStatus.FILL_LIST_EMPTY : HudStatus.LIST_NO_MATCH);
            deferTrenchFill(mine, pos, now + 20L);
            skipIteration.set(true);
            return;
        }
        int firstSupport = findTrenchSupport(mine, pos, null, -1);
        if (firstSupport < 0) {
            deferUnsupportedTrenchFill(mine, pos, now);
            return;
        }
        if (mine.trenchFillItems.length == 1 && !InventoryUtils.isHoldingAnyItem(mine.player(), mine.trenchFillItems)
                && !InventoryUtils.playerHasItemInInventory(mine.player(), mine.trenchFillItems[0])) {
            var standard = mine.trenchFillItems[0].getDefaultInstance();
            if (findTrenchSupport(mine, pos, standard, firstSupport) < 0) {
                if (!requestTrenchVariant(mine, pos, standard, firstSupport, now, skipIteration)) {
                    deferUnsupportedTrenchFill(mine, pos, now);
                }
                return;
            }
        }
        if (!selectTrenchMaterial(mine, pos, mine.trenchFillItems, now, skipIteration)) return;
        var material = mine.player().getMainHandItem();
        int support = findTrenchSupport(mine, pos, material, firstSupport);
        if (support < 0) {
            if (InventoryUtils.switchToBlockStateVariant(mine.player(), mine.trenchFillItems,
                    stack -> findTrenchSupport(mine, pos, stack, firstSupport) >= 0)) {
                material = mine.player().getMainHandItem();
                support = findTrenchSupport(mine, pos, material, firstSupport);
            } else if (RuntimeAccess.get().inventorySwitchGuard().isWaiting()) {
                waitForTrenchMaterialSync(mine, pos, now, skipIteration);
                return;
            }
        }
        if (support < 0) {
            Item rejected = material.getItem();
            var alternatives = Arrays.stream(mine.trenchFillItems)
                    .filter(item -> item != rejected && findTrenchSupport(mine, pos, item.getDefaultInstance(), firstSupport) >= 0)
                    .toArray(Item[]::new);
            if (Arrays.stream(alternatives).noneMatch(item -> InventoryUtils.playerHasItemInInventory(mine.player(), item))
                    && requestTrenchVariant(mine, pos, material, firstSupport, now, skipIteration)) return;
            if (alternatives.length > 0) {
                if (!selectTrenchMaterial(mine, pos, alternatives, now, skipIteration)) return;
                material = mine.player().getMainHandItem();
                support = findTrenchSupport(mine, pos, material, firstSupport);
            }
        }
        if (support < 0) {
            deferUnsupportedTrenchFill(mine, pos, now);
            return;
        }
        Direction supportDirection = TRENCH_SUPPORT_ORDER[support];
        BlockPos supportPos = pos.relative(supportDirection);
        if (!mine.actionBroker().queueClick(
                supportPos,
                supportDirection.getOpposite(),
                net.minecraft.world.phys.Vec3.ZERO,
                Implementation.isInteractive(mine.level().getBlockState(supportPos).getBlock()),
                1,
                mine.trenchFillItems.length == 1 ? mine.trenchFillItems : new Item[]{material.getItem()},
                ActionPort.ActionSource.MINE)) {
            deferTrenchFill(mine, pos, now + 2L);
            skipIteration.set(true);
            return;
        }
        var queuedLevel = mine.level();
        var queuedPlayer = mine.player();
        BlockPos queuedPos = pos.immutable();
        Object attempt = mine.trenchFill.reserveQueued(queuedPos, now);
        if (!mine.actionBroker().setQueueCompletionListener(completion -> {
            if (mine.level() != queuedLevel || mine.player() != queuedPlayer) return;
            long completedAt = queuedLevel.getGameTime();
            mine.trenchFill.completeQueued(queuedPos, attempt, completedAt, completion.isSent());
        }) || !mine.actionBroker().setQueueValidity(() -> mine.level() == queuedLevel && mine.player() == queuedPlayer
                && ConfigUtils.isEnable() && ConfigUtils.isMineMode()
                && Configs.Mine.MINE_TRENCH_MODE.getBooleanValue()
                && TrenchDiscovery.isWithinTrenchScope(mine, queuedPos)
                && mine.isFluid(queuedLevel.getBlockState(queuedPos)) && mine.canReachTrenchTarget(queuedPos))) {
            mine.trenchFill.completeQueued(queuedPos, attempt, now, false);
            mine.actionBroker().cancelQueue();
            mine.consumeExecution(false);
            skipIteration.set(true);
            return;
        }
        mine.actionBroker().setLook(new PlayerLook(supportDirection.getOpposite()));
        mine.actionBroker().setWaitForHorizontalLook(false);
        ActionPort.SendResult result = mine.actionBroker().sendQueue(mine.player());
        if (!result.isSent()) {
            skipIteration.set(true);
        }
    }

    private static void deferTrenchFill(MineHandler mine, BlockPos pos, long retryAt) {
        mine.trenchFill.defer(pos, retryAt);
    }

    private static void deferUnsupportedTrenchFill(MineHandler mine, BlockPos pos, long now) {
        deferTrenchFill(mine, pos, now + 10L);
        mine.consumeExecution(false);
    }

    private static boolean selectTrenchMaterial(MineHandler mine, BlockPos pos, Item[] items, long now, AtomicReference<Boolean> skipIteration) {
        if (InventoryUtils.switchToItems(mine.player(), items, MaterialRequest.Source.MINE)) {
            mine.missingMaterials().resolve(items, null);
            return true;
        }
        for (Item item : items) {
            if (InventoryUtils.playerHasItemInInventory(mine.player(), item)) {
                waitForTrenchMaterialSync(mine, pos, now, skipIteration);
                return false;
            }
        }
        mine.hudStats().recordStatus(HudStatsManager.Mode.MINE, HudStatus.MISSING_FILL_MATERIAL);
        mine.missingMaterials().recordMissing(items, null, null, now);
        mine.trenchFill.deferForInventory(pos, now + 20L);
        mine.consumeExecution(false);
        skipIteration.set(true);
        return false;
    }

    private static boolean requestTrenchVariant(MineHandler mine, BlockPos pos, ItemStack rejected, int firstSupport, long now,
                                         AtomicReference<Boolean> skipIteration) {
        if (mine.player().getAbilities().instabuild) return false;
        var variant = mine.trenchBoxes.findMatching(mine.player(), stack -> stack.is(rejected.getItem())
                && (stack.has(DataComponents.BLOCK_STATE) || rejected.has(DataComponents.BLOCK_STATE))
                && !ItemStack.isSameItemSameComponents(stack, rejected)
                && findTrenchSupport(mine, pos, stack, firstSupport) >= 0);
        if (variant == null) return false;
        var state = RuntimeAccess.get().materialRequests().requestTrenchVariant(variant).state();
        if (state != MaterialReservation.State.PENDING && state != MaterialReservation.State.AVAILABLE) return false;
        waitForTrenchMaterialSync(mine, pos, now, skipIteration);
        return true;
    }

    private static void waitForTrenchMaterialSync(MineHandler mine, BlockPos pos, long now, AtomicReference<Boolean> skipIteration) {
        mine.hudStats().recordStatus(HudStatsManager.Mode.MINE, HudStatus.WAITING_ITEM_SYNC);
        deferTrenchFill(mine, pos, now + 1L);
        mine.consumeExecution(false);
        skipIteration.set(true);
    }

    private static int findTrenchSupport(MineHandler mine, BlockPos pos, @Nullable ItemStack material, int firstSupport) {
        // Selecting the stack keeps the first reachable face. Check the held stack against it before trying later faces.
        for (int i = Math.max(firstSupport, 0); i < TRENCH_SUPPORT_ORDER.length; i++) {
            Direction direction = TRENCH_SUPPORT_ORDER[i];
            BlockPos support = pos.relative(direction);
            BlockState state = mine.level().getBlockState(support);
            Direction face = direction.getOpposite();
            if ((i == firstSupport || !BlockUtils.isReplaceable(state) && PrinterUtils.canBeClicked(mine.level(), support)
                    && canReachTrenchSupport(mine, support, face))
                    && (material == null || material.getItem() instanceof BlockItem item
                    && PrinterUtils.placesDryInTargetCell(mine.level(), mine.player(), pos, support, face, material, item,
                            new PlayerLook(face), Implementation.isInteractive(state.getBlock())))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean canReachTrenchSupport(MineHandler mine, BlockPos support, Direction clickedFace) {
        if (mine.player() == null) return false;
        Vec3 faceCenter = Vec3.atCenterOf(support).add(
                clickedFace.getStepX() * 0.5D,
                clickedFace.getStepY() * 0.5D,
                clickedFace.getStepZ() * 0.5D);
        double range = PlayerUtils.getPlayerBlockInteractionRange();
        return mine.player().getEyePosition().distanceToSqr(faceCenter) <= range * range;
    }
}
