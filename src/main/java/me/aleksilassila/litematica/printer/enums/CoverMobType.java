package me.aleksilassila.litematica.printer.enums;

import me.aleksilassila.litematica.printer.I18n;
import me.aleksilassila.litematica.printer.config.ConfigOptionListEntry;

/** Geometric spawn-space profiles, not complete natural spawning rules. */
public enum CoverMobType implements ConfigOptionListEntry<CoverMobType> {
    WITHER_SKELETON("witherSkeleton", "minecraft:wither_skeleton", 3),
    CREEPER("creeper", "minecraft:creeper", 2),
    SMALL_SLIME("smallSlime", "minecraft:slime", 1);

    private final I18n i18n;
    private final String entityId;
    private final int clearance;

    CoverMobType(String key, String entityId, int clearance) {
        this.i18n = I18n.of("coverMobType." + key);
        this.entityId = entityId;
        this.clearance = clearance;
    }

    @Override public I18n getI18n() { return i18n; }
    public String entityId() { return entityId; }
    public int clearance() { return clearance; }
}
