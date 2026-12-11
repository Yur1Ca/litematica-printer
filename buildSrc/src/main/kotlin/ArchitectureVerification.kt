import java.io.File
import java.nio.file.Files

internal fun verifySourceBoundaries(sourceRoot: File) {
    val violations = mutableListOf<String>()
    if (!sourceRoot.exists()) return

    Files.walk(sourceRoot.toPath()).use { paths ->
        paths.filter { Files.isRegularFile(it) && it.toString().endsWith(".java") }
            .forEach { path ->
                val relative = sourceRoot.toPath().relativize(path).toString().replace('\\', '/')
                val text = Files.readString(path)

                if (relative.contains("/core/")) {
                    val forbidden = listOf(
                        ".handler.",
                        ".mixin.",
                        ".printer.zxy.",
                        ".utils.mods.",
                        "fi.dy.masa.",
                        "net.fabricmc."
                    )
                    forbidden.filter(text::contains).forEach { dependency ->
                        violations += "$relative: core source depends on forbidden boundary '$dependency'"
                    }
                }

                // The runtime bridge is the only permitted process-wide mutable
                // reference. Core/runtime services keep mutable collections and
                // lifecycle state on instances so epoch reset remains explicit.
                if ((relative.contains("/core/") || relative.contains("/runtime/"))
                    && !relative.endsWith("/runtime/RuntimeAccess.java")
                    && Regex("\\bstatic\\s+(?:volatile\\s+)?(?:Map|Set|List|Deque|Queue|Collection)\\b")
                        .containsMatchIn(text)) {
                    violations += "$relative: core/runtime must not own mutable static collections"
                }

                if (relative.contains("/feature/")) {
                    val forbidden = listOf(".mixin.", ".printer.zxy.", ".utils.mods.")
                    forbidden.filter(text::contains).forEach { dependency ->
                        violations += "$relative: feature source depends on forbidden boundary '$dependency'"
                    }
                }

                if (relative.contains("/feature/") && relative.endsWith("Planner.java")) {
                    val forbidden = listOf(
                        ".handler.", ".runtime.", ".config.", ".integration.",
                        "net.minecraft.client.", ".network.", "ActionPort", "ActionManager",
                        "InventoryUtils", "MaterialSelector", "InteractionUtils", "sendPacket(",
                        "queueClick(", "setBlock(", "destroyBlock(", "RuntimeAccess"
                    )
                    forbidden.filter(text::contains).forEach { dependency ->
                        violations += "$relative: planner must only consume observations, forbidden '$dependency'"
                    }
                }
                if (relative.endsWith("/printer/ActionManager.java") && text.contains("Configs.Print")) {
                    violations += "$relative: feature reserve policy belongs at the composition boundary"
                }
                if (relative.endsWith("/utils/MaterialSelector.java")) {
                    listOf("RuntimeAccess", "QuickShulkerBridge", "InventoryUtils")
                        .filter(text::contains).forEach { dependency ->
                            violations += "$relative: material selection must use its execution boundary, forbidden '$dependency'"
                        }
                }
                if (listOf("/handler/handlers/FillHandler.java", "/handler/handlers/FluidHandler.java")
                        .any(relative::endsWith) && text.contains("Configs.Print")) {
                    violations += "$relative: shared placement settings must use SharedPlacementSettings"
                }
                if (listOf("/handler/FeatureModuleBase.java", "/handler/scan/ScanEngine.java")
                        .any(relative::endsWith)
                    && Regex("(?:private|protected|public)\\s+(?:final\\s+)?PrinterRuntime\\s+\\w+\\s*;")
                        .containsMatchIn(text)) {
                    violations += "$relative: retain only the runtime capabilities this service consumes"
                }
                if (relative.endsWith("/handler/TickScheduler.java") && text.contains("runtime.reset(")) {
                    violations += "$relative: feature toggles must not reset session transports"
                }

                if (relative.contains("/handler/handlers/")
                    && listOf(".mixin.", ".printer.zxy.", ".utils.mods.")
                        .any(text::contains)) {
                    violations += "$relative: feature handler must use an integration/interaction port"
                }

                // Blank lines are formatting, not orchestration complexity. Count
                // actual source lines so the size gate measures responsibilities
                // rather than whether a class uses generous spacing.
                val lineCount = text.lineSequence().count { it.isNotBlank() }
                if (relative.contains("/mixin/") && lineCount > 150) {
                    violations += "$relative: mixin has $lineCount lines (maximum 150)"
                }
                if (relative.endsWith("/handler/FeatureModuleBase.java") && lineCount > 400) {
                    violations += "$relative: orchestration base has $lineCount lines (maximum 400)"
                }
                if (relative.endsWith("/integration/quickshulker/OrderedStorageController.java")
                    && lineCount > 400) {
                    violations += "$relative: ordered-storage orchestrator has $lineCount lines (maximum 400)"
                }
                if (relative.endsWith("/utils/InventoryUtils.java") && lineCount > 400) {
                    violations += "$relative: inventory facade has $lineCount lines (maximum 400)"
                }
                if (relative.contains("/handler/handlers/bedrock/")
                    && listOf(
                        "BedrockEngine.java",
                        "BedrockAdmissionController.java",
                        "BedrockCleanupCoordinator.java",
                        "BedrockTargetRegistry.java",
                        "BedrockTargetExecutor.java",
                        "BedrockTarget.java"
                    ).any(relative::endsWith)
                    && lineCount > 400) {
                    violations += "$relative: bedrock component has $lineCount lines (maximum 400)"
                }

                if (relative.contains("/printer/zxy/")
                    || text.contains(".printer.zxy.")) {
                    violations += "$relative: legacy zxy production dependency is forbidden"
                }

                if (text.contains("PrinterRuntime.get()")) {
                    violations += "$relative: business code must use an injected runtime or RuntimeAccess bridge"
                }

                if (relative.endsWith("MixinConfigBase.java")
                    || relative.endsWith("MixinIConfigBase.java")) {
                    violations += "$relative: global MaLiLib config mixins are forbidden"
                }

                val tweakerooCompatibilityAdapter = relative.endsWith("/utils/mods/TweakerooUtils.java")
                val miningDurabilityGuard = relative.endsWith("/interaction/MiningDurabilityGuard.java")
                if (!tweakerooCompatibilityAdapter && !miningDurabilityGuard && listOf(
                        "switchToSafeTool",
                        "getCurrentToolSafeBreakBudget",
                        "protectCurrentToolBeforeBreak",
                        "isToolAllowedByDurabilityProtection",
                        "ITEM_SWAP_DURABILITY_THRESHOLD"
                    ).any(text::contains)) {
                    violations += "$relative: durability policy must stay in MiningDurabilityGuard or the Tweakeroo compatibility adapter"
                }

                if (relative.endsWith("/guide/Guides.java")
                    && (text.contains("java.lang.reflect") || text.contains("newInstance("))) {
                    violations += "$relative: guide hot path must use cached factories, not reflection"
                }

                if (relative.contains("/handler/handlers/")
                    && (text.contains("QuickShulker") || text.contains("TakeItOut"))) {
                    violations += "$relative: feature handler depends on a concrete inventory integration"
                }

                if (relative.contains("/handler/handlers/")
                    && (text.contains("ActionBroker") || text.contains("ActionManager"))) {
                    violations += "$relative: feature handler must depend on ActionPort, not the queue implementation"
                }

                if (relative.contains("/handler/handlers/")
                    && text.contains("ScanCache")) {
                    violations += "$relative: feature handler must depend on ScanEngine, not ScanCache internals"
                }

                if (relative.contains("/handler/handlers/")
                    && text.contains("PrinterRuntime.get()")
                    && !relative.endsWith("/bedrock/BedrockController.java")
                    && !relative.endsWith("/bedrock/BedrockPlacer.java")) {
                    violations += "$relative: feature handler must use injected runtime services"
                }

                if ((relative.contains("/handler/scan/")
                        || relative.contains("/printer/action/")
                        || relative.contains("/integration/"))
                    && text.contains("ClientPlayerTickManager")) {
                    violations += "$relative: boundary must use RuntimeScope clock, not legacy tick facade"
                }

                if (relative.endsWith("/mixin/printer/litematica/MixinInventoryUtils.java")
                    && text.contains("getPickBlockTargetSlot")) {
                    violations += "$relative: must not replace Litematica's global pick-slot policy"
                }

                if (relative.contains("/mixin/")
                    && Regex("priority\\s*=\\s*(?!1000\\b)\\d+").containsMatchIn(text)
                    && !text.contains("Priority rationale:")) {
                    violations += "$relative: non-default Mixin priority has no documented rationale"
                }

            }
    }

    if (violations.isNotEmpty()) {
        throw org.gradle.api.GradleException(
            "Architecture verification failed:\n" + violations.sorted().joinToString("\n")
        )
    }
}
