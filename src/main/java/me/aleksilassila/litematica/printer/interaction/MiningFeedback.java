package me.aleksilassila.litematica.printer.interaction;

import me.aleksilassila.litematica.printer.PrinterDebug;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.LiquidBlock;
//#if MC < 260400
import net.minecraft.world.level.block.SoundType;
//#endif
import net.minecraft.world.level.block.state.BlockState;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** Delayed-destroy observations and local mining sounds, separate from packet sequencing. */
final class MiningFeedback {
    private final Minecraft client;
    private final Map<BlockPos, Long> pendingDelayedDestroys = new LinkedHashMap<>();
    private float hitSoundTicks;

    MiningFeedback(Minecraft client) {
        this.client = client;
    }

    void reset() {
        this.pendingDelayedDestroys.clear();
        this.resetHitSound();
    }

    void addPending(BlockPos pos, long deadline) {
        if (pos != null) this.pendingDelayedDestroys.put(pos.immutable(), deadline);
    }

    boolean hasPending(BlockPos pos) {
        return pos != null && this.pendingDelayedDestroys.containsKey(pos);
    }

    void removePending(BlockPos pos) {
        if (pos != null) this.pendingDelayedDestroys.remove(pos);
    }

    void cleanupPending(ClientLevel level, long currentTick) {
        Iterator<Map.Entry<BlockPos, Long>> iterator = this.pendingDelayedDestroys.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<BlockPos, Long> entry = iterator.next();
            BlockPos pos = entry.getKey();
            BlockState state = level.getBlockState(pos);
            if (state.isAir() || state.getBlock() instanceof LiquidBlock) {
                iterator.remove();
                continue;
            }
            if (currentTick >= entry.getValue()) {
                iterator.remove();
                if (PrinterDebug.MINE_TIMEOUT.sample()) PrinterDebug.log("mine confirmation expired pos={} deadline={} state={}",
                        pos, entry.getValue(), state);
            }
        }
    }

    void resetHitSound() {
        this.hitSoundTicks = 0.0F;
    }

    void playHitSound(LocalPlayer player, ClientLevel level, BlockState state, BlockPos pos, boolean force) {
        if (state.isAir()) return;
        if (!force && this.hitSoundTicks % 4.0F != 0.0F) {
            this.hitSoundTicks += 1.0F;
            return;
        }
        //#if MC >= 260400
        //$$ var sound = state.getSounds(level);
        //$$ sound.hitSound().ifPresent(event ->
        //$$         this.client.getSoundManager().play(new SimpleSoundInstance(
        //$$                 event, net.minecraft.sounds.SoundSource.BLOCKS,
        //$$                 Math.max((sound.volume() + 1.0F) / 4.0F, 0.35F), sound.pitch() * 0.5F,
        //$$                 SoundInstance.createUnseededRandom(), pos)));
        //#else
        SoundType sound = state.getSoundType();
        this.client.getSoundManager().play(new SimpleSoundInstance(
                sound.getHitSound(), net.minecraft.sounds.SoundSource.BLOCKS,
                Math.max((sound.getVolume() + 1.0F) / 4.0F, 0.35F), sound.getPitch() * 0.5F,
                SoundInstance.createUnseededRandom(), pos));
        //#endif
        this.hitSoundTicks += 1.0F;
    }

    void playBreakSound(BlockPos pos, BlockState state) {
        if (pos == null || state == null || state.isAir()) return;
        //#if MC >= 260400
        //$$ if (this.client.level == null) return;
        //$$ var sound = state.getSounds(this.client.level);
        //$$ sound.breakSound().ifPresent(event ->
        //$$         this.client.getSoundManager().play(new SimpleSoundInstance(
        //$$                 event, net.minecraft.sounds.SoundSource.BLOCKS,
        //$$                 Math.max((sound.volume() + 1.0F) / 2.0F, 0.7F), sound.pitch() * 0.8F,
        //$$                 SoundInstance.createUnseededRandom(), pos)));
        //#else
        SoundType sound = state.getSoundType();
        this.client.getSoundManager().play(new SimpleSoundInstance(
                sound.getBreakSound(), net.minecraft.sounds.SoundSource.BLOCKS,
                Math.max((sound.getVolume() + 1.0F) / 2.0F, 0.7F), sound.getPitch() * 0.8F,
                SoundInstance.createUnseededRandom(), pos));
        //#endif
    }
}
