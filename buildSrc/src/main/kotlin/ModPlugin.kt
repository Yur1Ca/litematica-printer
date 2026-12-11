import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.DuplicatesStrategy
import org.gradle.api.plugins.BasePluginExtension
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.language.jvm.tasks.ProcessResources
import org.gradle.kotlin.dsl.*
import org.gradle.api.plugins.JavaPlugin
import org.gradle.api.tasks.testing.Test
import org.gradle.testing.jacoco.tasks.JacocoCoverageVerification
import org.gradle.testing.jacoco.tasks.JacocoReport

@Suppress("unused")
abstract class ModPlugin : Plugin<Project> {
    override fun apply(project: Project) = with(project) {
        pluginManager.apply("java")
        pluginManager.apply("jacoco")

        configureArchives()
        configureJava()
        configureLombok()
        configureJavaCompile()
        configureTestWorkers()
        configureResources()
        configureJar()
        configureCoreCoverage()
        configureArchitectureVerification()
    }

    private fun Project.configureCoreCoverage() {
        val coreClasses = { source: org.gradle.api.file.FileCollection ->
            files(source.files.map { directory ->
                fileTree(directory) {
                    include("me/aleksilassila/litematica/printer/core/**/*.class")
                    exclude("**/*\$*")
                }
            })
        }
        tasks.named<JacocoReport>("jacocoTestReport").configure {
            dependsOn(tasks.named("test"))
            classDirectories.setFrom(coreClasses(classDirectories))
            reports {
                xml.required.set(true)
                html.required.set(true)
                csv.required.set(false)
            }
        }
        tasks.named<JacocoCoverageVerification>("jacocoTestCoverageVerification").configure {
            dependsOn(tasks.named("test"))
            classDirectories.setFrom(coreClasses(classDirectories))
            violationRules {
                rule {
                    limit {
                        counter = "LINE"
                        value = "COVEREDRATIO"
                        minimum = "0.85".toBigDecimal()
                    }
                    limit {
                        counter = "BRANCH"
                        value = "COVEREDRATIO"
                        minimum = "0.75".toBigDecimal()
                    }
                }
            }
        }
        tasks.named("check").configure {
            dependsOn(tasks.named("jacocoTestCoverageVerification"))
        }
    }

    private fun Project.configureArchives() {
        extensions.configure<BasePluginExtension> {
            archivesName.set(modArchivesBaseName)
        }
    }

    private fun Project.configureJava() {
        extensions.configure<JavaPluginExtension> {
            sourceCompatibility = javaVersion
            targetCompatibility = javaVersion
        }
    }

    private fun Project.configureLombok() {
        pluginManager.withPlugin("java") {
            dependencies.add(
                JavaPlugin.COMPILE_ONLY_CONFIGURATION_NAME,
                "org.projectlombok:lombok:$lombokVersion"
            )
            dependencies.add(
                JavaPlugin.ANNOTATION_PROCESSOR_CONFIGURATION_NAME,
                "org.projectlombok:lombok:$lombokVersion"
            )
        }
    }

    private fun Project.configureJavaCompile() {
        tasks.withType<JavaCompile>().configureEach {
            options.encoding = "UTF-8"
            if (mcVersionInt == 12111) {
                options.release.set(21)
            }
            options.compilerArgs.addAll(
                listOf(
                    "-Xlint:deprecation",
                    "-Xlint:unchecked"
                )
            )
        }
    }

    private fun Project.configureTestWorkers() {
        tasks.withType<Test>().configureEach {
            // Keep the test-only JIT safeguards below without printing each compiler command.
            jvmArgs("-XX:CompileCommand=quiet")
            // Bedrock fixtures swap the cached final CLIENT via Unsafe. Keep this tiny reader
            // interpreted so JIT constant folding cannot retain a previous test's inventory.
            jvmArgs("-XX:CompileCommand=exclude,me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockInventory::count")
            // Range fixtures also replace a cached final client. A compiled reader can retain
            // the initial null across fixtures even after Unsafe installs the current client.
            jvmArgs("-XX:CompileCommand=exclude,me.aleksilassila.litematica.printer.utils.minecraft.PlayerUtils::isWithinWorkInteractedEuclideanRange")
            jvmArgs("-XX:CompileCommand=exclude,me.aleksilassila.litematica.printer.utils.minecraft.PlayerUtils::isWithinWorkInteractedCubeRange")
            jvmArgs("-XX:CompileCommand=exclude,me.aleksilassila.litematica.printer.utils.minecraft.PlayerUtils::isWithinWorkInteractedManhattanRange")
            jvmArgs("-XX:CompileCommand=exclude,me.aleksilassila.litematica.printer.utils.minecraft.PlayerUtils::getPlayerBlockInteractionRange")
            // The bedrock interaction gate reads ConfigUtils' replaced final client too;
            // hot cleanup scans must not bind the next fixture to the previous player.
            jvmArgs("-XX:CompileCommand=exclude,me.aleksilassila.litematica.printer.handler.handlers.bedrock.BedrockRangePolicy::canInteract")
            // Packet fixtures replace the same final client; a hot factory can otherwise
            // inline the bootstrap null instead of the current fixture's connection.
            jvmArgs("-XX:CompileCommand=exclude,me.aleksilassila.litematica.printer.utils.minecraft.NetworkUtils::createPacket")
            // The larger survival matrix also warms the final send overloads after fixture client swaps.
            jvmArgs("-XX:CompileCommand=exclude,me.aleksilassila.litematica.printer.utils.minecraft.NetworkUtils::sendPacket")
            // Pending queries share the same Unsafe-replaced final client in queue/rail fixtures.
            jvmArgs("-XX:CompileCommand=exclude,me.aleksilassila.litematica.printer.utils.InteractionUtils::isPendingDelayedDestroy")
            // Mining fixtures replace the same final client. A warmed canBreakBlock can otherwise
            // keep reading stone from the preceding fixture after the new world contains air.
            jvmArgs("-XX:CompileCommand=exclude,me.aleksilassila.litematica.printer.utils.InteractionUtils::canBreakBlock")
            // Print fixtures replace ConfigUtils' final client; a hot inherited read must not
            // bind a later schematic context to an earlier fixture's player and inventory.
            jvmArgs("-XX:CompileCommand=exclude,me.aleksilassila.litematica.printer.handler.handlers.PrintHandler::canIterationBlockPos")
            // Batch routing reads that same final cache. Keep fixture packets on the
            // currently installed connection instead of one retained by compiled code.
            jvmArgs("-XX:CompileCommand=exclude,me.aleksilassila.litematica.printer.utils.minecraft.NetworkUtils::canSendPacketBatch")
            jvmArgs("-XX:CompileCommand=exclude,me.aleksilassila.litematica.printer.utils.minecraft.NetworkUtils::sendPacketBatch")
            // Test fixtures and third-party libraries use Unsafe on Java 25.
            jvmArgs("--sun-misc-unsafe-memory-access=allow")
        }
    }

    private fun Project.configureResources() {
        tasks.withType<ProcessResources>().configureEach {
            inputs.properties(placeholderProps)
            filesMatching(listOf("*.mixins.json", "*.mod.json")) {
                expand(placeholderProps)
            }
        }
    }

    private fun Project.configureJar() {
        tasks.withType<Jar>().configureEach {
            from(rootProject.file("LICENSE.md")) {
                rename { "LICENSE_${modArchivesBaseName}" }
            }
            duplicatesStrategy = DuplicatesStrategy.EXCLUDE
            manifest {
                attributes(
                    mapOf(
                        "Implementation-Title" to project.name,
                        "Implementation-Version" to project.version
                    )
                )
            }
        }
    }

    private fun Project.configureArchitectureVerification() {
        val taskName = "verifyArchitecture"
        val verification = rootProject.tasks.findByName(taskName)?.let { rootProject.tasks.named(taskName) }
            ?: rootProject.tasks.register(taskName) {
                group = "verification"
                description = "Checks architectural dependency boundaries in shared production sources"
                val sourceRoot = rootProject.file("src/main/java")
                inputs.dir(sourceRoot)
                doLast {
                    verifySourceBoundaries(sourceRoot)
                }
            }

        tasks.named("check").configure {
            dependsOn(verification)
        }
    }
}
