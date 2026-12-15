package me.aleksilassila.litematica.printer.config;

import fi.dy.masa.malilib.config.options.ConfigBoolean;

/** Experimental automatic bucket placement: both fluids require explicit opt-in. */
public final class BucketPrintOptions extends ConfigBuilders {
    private BucketPrintOptions() {}
    public static final ConfigBoolean WATER = toggle("printWaterBuckets", false);
    public static final ConfigBoolean LAVA = toggle("printLavaBuckets", false);
}
