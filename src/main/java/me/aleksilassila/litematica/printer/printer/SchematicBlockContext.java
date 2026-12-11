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

@ToString
public class SchematicBlockContext {
    public final Minecraft client;
    public final ClientLevel level;
    public final WorldSchematic schematic;
    public final BlockPos blockPos;
    public final BlockState currentState;
    public final BlockState requiredState;

    public SchematicBlockContext(Minecraft client, ClientLevel level, WorldSchematic schematic, BlockPos blockPos) {
        this.client = client;
        this.level = level;
        this.schematic = schematic;
        this.blockPos = blockPos;
        this.currentState = level.getBlockState(blockPos);
        this.requiredState = schematic.getBlockState(blockPos);
    }

    public SchematicBlockContext offset(Direction direction, int steps) {
        return new SchematicBlockContext(client, level, schematic, blockPos.relative(direction, steps));
    }

    public SchematicBlockContext offset(Direction direction) {
        return new SchematicBlockContext(client, level, schematic, blockPos.relative(direction));
    }

    public MutableComponent requiredBlockName() {
        return requiredState.getBlock().getName();
    }

    public BlockMatchResult compare(Property<?>... propertiesToIgnore) {
        return BlockMatchResult.compare(this, propertiesToIgnore);
    }
}
