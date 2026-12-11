package me.aleksilassila.litematica.printer.config;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import fi.dy.masa.malilib.config.ConfigUtils;
import fi.dy.masa.malilib.util.data.json.JsonUtils;
import me.aleksilassila.litematica.printer.Reference;

import java.io.File;
import java.util.List;

final class PrinterConfigFile {
    private PrinterConfigFile() {}

    private static final String FILE_PATH = "./config/" + Reference.MOD_ID + ".json";
    private static final File CONFIG_DIR = new File("./config");
    private static final int CONFIG_SCHEMA_VERSION = 4;
    private static final List<String> DEFAULT_COVER_BLOCK_FILTERS = List.of(
            "#minecraft:carpets",
            "#minecraft:slabs",
            "#minecraft:rails"
    );

    static void load() {
        File settingFile = new File(FILE_PATH);
        if (settingFile.isFile() && settingFile.exists()) {
            JsonElement jsonElement = JsonUtils.parseJsonFile(settingFile.toPath());
            if (jsonElement != null && jsonElement.isJsonObject()) {
                JsonObject obj = jsonElement.getAsJsonObject();
                boolean performanceMigrated = readOptions(obj);
                int schemaVersion = schemaVersion(obj);
                if (schemaVersion < 3) {
                    if (isLegacyCoverBlockList(Configs.Cover.COVER_BLOCK_LIST.getStrings())) {
                        Configs.Cover.COVER_BLOCK_LIST.setStrings(DEFAULT_COVER_BLOCK_FILTERS);
                    }
                    // The old field defaulted to true but was a no-op. Do not turn that
                    // persisted compatibility value into a new runtime behavior on upgrade.
                    Configs.Break.BREAK_USE_DELAYED_DESTROY.setBooleanValue(false);
                }
                if (schemaVersion < CONFIG_SCHEMA_VERSION || performanceMigrated) {
                    save();
                }
            }
        }
    }

    private static int schemaVersion(JsonObject root) {
        JsonElement version = root.get("configSchemaVersion");
        return version != null && version.isJsonPrimitive() && version.getAsJsonPrimitive().isNumber()
                ? version.getAsInt() : 0;
    }

    /** Reads the saved options and reports whether obsolete performance controls need rewriting. */
    static boolean readOptions(JsonObject root) {
        boolean migrated = false;
        JsonElement section = root.get(Reference.MOD_ID);
        if (section != null && section.isJsonObject()) {
            JsonObject values = section.getAsJsonObject();
            List<String> legacyKeys = List.of("scanTimeBudgetMs", "iterationTimeBudgetMs",
                    "scanWorkLimitPerTick", "iterationCandidatesPerTick", "scanCacheSizeMiB", "lazyEnterTicks");
            migrated = legacyKeys.stream().anyMatch(values::has);
            if (migrated && !values.has("workPerTick")) {
                long amount = Math.max(legacyPositiveNumber(values, "scanWorkLimitPerTick"),
                        legacyPositiveNumber(values, "iterationCandidatesPerTick"));
                if (amount == 0) {
                    amount = Math.max(legacyPositiveNumber(values, "scanTimeBudgetMs"),
                            legacyPositiveNumber(values, "iterationTimeBudgetMs")) * 4096L;
                }
                values.addProperty("workPerTick", amount == 0 ? Configs.Core.WORK_PER_TICK.getDefaultIntegerValue()
                        : Math.clamp(amount, 256L, 131072L));
            }
            legacyKeys.forEach(values::remove);
        }
        ConfigUtils.readConfigBase(root, Reference.MOD_ID, Configs.OPTIONS);
        if (schemaVersion(root) < 4 && section != null && section.isJsonObject()) {
            // Preview previously defaulted on behind the operation-history switch.
            var values = section.getAsJsonObject();
            boolean historyWasOn = values.has(Configs.Highlight.ENABLED.getName()) && Configs.Highlight.ENABLED.getBooleanValue();
            boolean previewWasOn = !values.has(Configs.Highlight.NEXT_ENABLED.getName()) || Configs.Highlight.NEXT_ENABLED.getBooleanValue();
            Configs.Highlight.NEXT_ENABLED.setBooleanValue(historyWasOn && previewWasOn);
        }
        return migrated;
    }

    private static long legacyPositiveNumber(JsonObject values, String key) {
        JsonElement value = values.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return 0L;
        double number = value.getAsDouble();
        return Double.isFinite(number) && number > 0 ? (long) Math.min(number, 131072L) : 0L;
    }

    static void save() {
        File settingFile = new File(FILE_PATH);
        if ((CONFIG_DIR.exists() && CONFIG_DIR.isDirectory()) || CONFIG_DIR.mkdirs()) {
            JsonObject configRoot = new JsonObject();
            configRoot.addProperty("configSchemaVersion", CONFIG_SCHEMA_VERSION);
            ConfigUtils.writeConfigBase(configRoot, Reference.MOD_ID, Configs.OPTIONS);
            JsonUtils.writeJsonToFile(configRoot, settingFile.toPath());
        }
    }
    private static boolean isLegacyCoverBlockList(List<String> filters) {
        if (filters == null || filters.size() != 1) {
            return false;
        }
        String filter = filters.get(0);
        return "minecraft:smooth_stone_slab".equals(filter)
                || "minecraft:tuff_slab".equals(filter);
    }
}
