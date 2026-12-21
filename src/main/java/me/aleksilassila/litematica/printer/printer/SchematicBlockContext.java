package me.aleksilassila.litematica.printer.printer;

import fi.dy.masa.litematica.world.WorldSchematic;
import lombok.ToString;
import me.aleksilassila.litematica.printer.enums.BlockMatchResult;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.function.Predicate;

@ToString
public class SchematicBlockContext {
    public final Minecraft client;
    public final ClientLevel level;
    public final WorldSchematic schematic;
    public final BlockPos blockPos;
    public final BlockState currentState;
    public final BlockState requiredState;
    public final Predicate<BlockPos> repairAllowed;

    public SchematicBlockContext(Minecraft client, ClientLevel level, WorldSchematic schematic, BlockPos blockPos) {
        this(client, level, schematic, blockPos, pos -> true);
    }

    public SchematicBlockContext(Minecraft client, ClientLevel level, WorldSchematic schematic, BlockPos blockPos,
                                 Predicate<BlockPos> repairAllowed) {
        this.repairAllowed = repairAllowed;
        this.client = client;
        this.level = level;
        this.schematic = schematic;
        this.blockPos = blockPos;
        this.currentState = level.getBlockState(blockPos);
        this.requiredState = schematic.getBlockState(blockPos);
    }

    public SchematicBlockContext offset(Direction direction, int steps) {
        return new SchematicBlockContext(client, level, schematic, blockPos.relative(direction, steps), repairAllowed);
    }

    public SchematicBlockContext offset(Direction direction) {
        return new SchematicBlockContext(client, level, schematic, blockPos.relative(direction), repairAllowed);
    }

    public MutableComponent requiredBlockName() {
        return requiredState.getBlock().getName();
    }

    public BlockMatchResult compare(Property<?>... propertiesToIgnore) {
        return BlockMatchResult.compare(this, propertiesToIgnore);
    }
}
