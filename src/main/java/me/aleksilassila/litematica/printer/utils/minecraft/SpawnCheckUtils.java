package me.aleksilassila.litematica.printer.utils.minecraft;

import me.aleksilassila.litematica.printer.enums.CoverMobType;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.EntityType;
//#if MC > 260100
//$$ import net.minecraft.world.entity.EntityTypes;
//#endif
import net.minecraft.world.level.Level;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.block.state.BlockState;

import java.util.function.IntPredicate;

/** Spawn checks shared by features that need to cover hostile-mob spawn spaces. */
public final class SpawnCheckUtils {
    private static final EntityType<?> CREEPER_ENTITY = resolveEntityType(CoverMobType.CREEPER.entityId());
    private static final EntityType<?> WITHER_SKELETON_ENTITY = resolveEntityType(CoverMobType.WITHER_SKELETON.entityId());
    private static final EntityType<?> SLIME_ENTITY = resolveEntityType(CoverMobType.SMALL_SLIME.entityId());

    private SpawnCheckUtils() {
    }

    /** Compatibility entry point for the wither-skeleton cover profile. */
    public static boolean canWitherSkeletonSpawn(Level level, BlockPos spawnPos) {
        return hasCoverableSpace(level, spawnPos, CoverMobType.WITHER_SKELETON);
    }

    /**
     * Checks a valid supporting block and unobstructed block cells for the selected
     * profile. Does not determine biome, slime chunks, light, difficulty, mob caps,
     * or server-specific spawn rules. Small slime is a one-block-space approximation.
     */
    public static boolean hasCoverableSpace(Level level, BlockPos spawnPos, CoverMobType profile) {
        EntityType<?> entity = switch (profile) {
            case WITHER_SKELETON -> WITHER_SKELETON_ENTITY;
            case CREEPER -> CREEPER_ENTITY;
            case SMALL_SLIME -> SLIME_ENTITY;
        };
        BlockPos belowPos = spawnPos.below();
        BlockState below = level.getBlockState(belowPos);
        if (!below.isValidSpawn(level, belowPos, entity)) return false;
        return hasClearance(profile, offset -> {
            BlockPos pos = spawnPos.above(offset);
            return isClearForSpawn(level, pos, level.getBlockState(pos), entity);
        });
    }

    static boolean hasClearance(CoverMobType profile, IntPredicate clearAtHeight) {
        for (int offset = 0; offset < profile.clearance(); offset++) {
            if (!clearAtHeight.test(offset)) return false;
        }
        return true;
    }

    private static EntityType<?> resolveEntityType(String id) {
        // Use each version's entity holder directly so field references are checked at compile time.
        return switch (id) {
            //#if MC > 260100
            //$$ case "minecraft:creeper" -> EntityTypes.CREEPER;
            //$$ case "minecraft:wither_skeleton" -> EntityTypes.WITHER_SKELETON;
            //$$ case "minecraft:slime" -> EntityTypes.SLIME;
            //#else
            case "minecraft:creeper" -> EntityType.CREEPER;
            case "minecraft:wither_skeleton" -> EntityType.WITHER_SKELETON;
            case "minecraft:slime" -> EntityType.SLIME;
            //#endif
            default -> throw new IllegalArgumentException("Unsupported entity type " + id);
        };
    }

    private static boolean isClearForSpawn(
            Level level,
            BlockPos pos,
            BlockState state,
            EntityType<?> entityType
    ) {
        return NaturalSpawner.isValidEmptySpawnBlock(
                level,
                pos,
                state,
                state.getFluidState(),
                entityType
        );
    }
}
