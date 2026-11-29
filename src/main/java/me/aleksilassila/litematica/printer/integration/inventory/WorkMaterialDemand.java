package me.aleksilassila.litematica.printer.integration.inventory;

import me.aleksilassila.litematica.printer.config.Configs;
import me.aleksilassila.litematica.printer.runtime.RuntimeAccess;
import me.aleksilassila.litematica.printer.utils.ConfigUtils;
import net.minecraft.world.item.Item;

/** Materials still owned by scheduled work, including the gap between two inventory requests. */
public final class WorkMaterialDemand {
    public static final int RECENT_USE_PROTECTION_TICKS = 40;

    private WorkMaterialDemand() { }

    public static boolean needs(Item item) {
        if (!Configs.Core.WORK_SWITCH.getBooleanValue()) return false;
        var runtime = RuntimeAccess.currentOrNull();
        if (runtime == null || runtime.modules() == null) return false;
        var modules = runtime.modules();
        return ConfigUtils.isPrintMode() && modules.print().needsMaterial(item)
                || ConfigUtils.isBedrockMode() && modules.bedrock().needsMaterial(item);
    }
}
