package com.glureau.k2d

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class K2DIncrementalKspTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun setupProject(): File {
        val projectDir = tempFolder.newFolder("k2d-incremental-sample")
        val compilerClasspath = System.getProperty("k2d.compilerClasspath")
            .split(File.pathSeparator)
            .joinToString(", ") { "\"${it.replace("\\", "\\\\")}\"" }
        val libJar = System.getProperty("k2d.libJar").replace("\\", "\\\\")

        File(projectDir, "settings.gradle.kts").writeText(
            """
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                    mavenCentral()
                    google()
                }
            }
            rootProject.name = "k2d-incremental-sample"
            """.trimIndent()
        )

        File(projectDir, "gradle.properties").writeText(
            """
            ksp.incremental=true
            """.trimIndent()
        )

        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins {
                kotlin("jvm")
                id("com.google.devtools.ksp")
                id("com.glureau.k2d")
            }

            repositories {
                mavenCentral()
            }

            dependencies {
                implementation(files("$libJar"))
                ksp(files($compilerClasspath))
            }
            """.trimIndent()
        )

        // Package 1: commands with a doc.kt that has NO class imports (mirrors OMS write/command/doc.kt)
        writeSource(
            projectDir,
            "pkg/commands/doc.kt",
            """
            @file:K2DMarkdownClassTable(symbolSelector = K2DSymbolSelectorAnnotation())

            package pkg.commands

            import com.glureau.k2d.K2DMarkdownClassTable
            import com.glureau.k2d.K2DSymbolSelectorAnnotation
            """.trimIndent()
        )
        writeSource(
            projectDir,
            "pkg/commands/AddPackage.kt",
            """
            package pkg.commands

            data class AddPackage(val id: String)
            """.trimIndent()
        )

        // Package 2: events with a doc.kt that has NO class imports (mirrors OMS common/event/doc.kt)
        writeSource(
            projectDir,
            "pkg/events/doc.kt",
            """
            @file:K2DMarkdownClassTable(symbolSelector = K2DSymbolSelectorAnnotation())

            package pkg.events

            import com.glureau.k2d.K2DMarkdownClassTable
            import com.glureau.k2d.K2DSymbolSelectorAnnotation
            """.trimIndent()
        )
        writeSource(
            projectDir,
            "pkg/events/PackageWasAdded.kt",
            """
            package pkg.events

            data class PackageWasAdded(val id: String)
            """.trimIndent()
        )

        // Package 3: models with a doc.kt that explicitly references Order::class (mirrors OMS common/model/doc.kt)
        writeSource(
            projectDir,
            "pkg/models/doc.kt",
            """
            @file:K2DMarkdownClassTable(symbolSelector = K2DSymbolSelectorAnnotation())
            @file:K2DMarkdownClassTable(
                name = "order-kdoc",
                symbolSelector = K2DSymbolSelectorAnnotation(
                    includesCurrentPackage = false,
                    includesClasses = [Order::class],
                ),
            )
            @file:K2DMermaidGraph(
                name = "order-overview",
                symbolSelector = K2DSymbolSelectorAnnotation(
                    includesCurrentPackage = false,
                    includesClasses = [Order::class],
                ),
            )

            package pkg.models

            import com.glureau.k2d.K2DMarkdownClassTable
            import com.glureau.k2d.K2DMermaidGraph
            import com.glureau.k2d.K2DSymbolSelectorAnnotation
            """.trimIndent()
        )
        writeSource(
            projectDir,
            "pkg/models/Order.kt",
            """
            package pkg.models

            /** Original order docs */
            data class Order(val id: String)
            """.trimIndent()
        )

        return projectDir
    }

    private fun writeSource(projectDir: File, relativePath: String, content: String): File {
        val file = File(projectDir, "src/main/kotlin/$relativePath")
        file.parentFile.mkdirs()
        file.writeText(content)
        return file
    }

    private fun runKsp(projectDir: File) =
        GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("kspKotlin", "--stacktrace")
            .build()

    private fun generatedMarkdowns(projectDir: File): Map<String, String> {
        val resourcesDir = File(projectDir, "build/generated/ksp/main/resources")
        if (!resourcesDir.exists()) return emptyMap()
        return resourcesDir.walkTopDown()
            .filter { it.isFile && it.extension == "md" }
            .associate { it.relativeTo(resourcesDir).invariantSeparatorsPath to it.readText() }
    }

    @Test
    fun `incremental KSP preserves markdowns from untouched packages and tracks doc file changes`() {
        val projectDir = setupProject()

        // 1. Initial clean KSP run
        val cleanBuild = runKsp(projectDir)
        assertEquals(TaskOutcome.SUCCESS, cleanBuild.task(":kspKotlin")?.outcome)
        val initialFiles = generatedMarkdowns(projectDir)
        assertEquals(
            setOf(
                "order-kdoc.md",
                "order-overview.md",
                "pkg/commands/AddPackage_table.md",
                "pkg/events/PackageWasAdded_table.md",
                "pkg/models/Order_table.md",
            ),
            initialFiles.keys,
        )

        // 2. Edit ONLY Order.kt -> incremental KSP run MUST preserve commands and events markdowns
        writeSource(
            projectDir,
            "pkg/models/Order.kt",
            """
            package pkg.models

            /** Updated order docs */
            data class Order(val id: String, val note: String)
            """.trimIndent()
        )
        val afterModelEdit = runKsp(projectDir)
        assertEquals(TaskOutcome.SUCCESS, afterModelEdit.task(":kspKotlin")?.outcome)
        val afterModelEditFiles = generatedMarkdowns(projectDir)
        assertEquals(
            setOf(
                "order-kdoc.md",
                "order-overview.md",
                "pkg/commands/AddPackage_table.md",
                "pkg/events/PackageWasAdded_table.md",
                "pkg/models/Order_table.md",
            ),
            afterModelEditFiles.keys,
        )
        assertTrue(afterModelEditFiles.getValue("pkg/models/Order_table.md").contains("Updated order docs"))
        assertTrue(afterModelEditFiles.getValue("pkg/models/Order_table.md").contains("note"))

        // 3. Add a new command -> incremental KSP run generates the new file and keeps all existing ones
        val removePackageFile = writeSource(
            projectDir,
            "pkg/commands/RemovePackage.kt",
            """
            package pkg.commands

            data class RemovePackage(val id: String)
            """.trimIndent()
        )
        val afterAdd = runKsp(projectDir)
        assertEquals(TaskOutcome.SUCCESS, afterAdd.task(":kspKotlin")?.outcome)
        assertEquals(
            setOf(
                "order-kdoc.md",
                "order-overview.md",
                "pkg/commands/AddPackage_table.md",
                "pkg/commands/RemovePackage_table.md",
                "pkg/events/PackageWasAdded_table.md",
                "pkg/models/Order_table.md",
            ),
            generatedMarkdowns(projectDir).keys,
        )

        // 4. Delete the added command -> incremental KSP run removes its markdown and keeps all others
        assertTrue(removePackageFile.delete())
        val afterDelete = runKsp(projectDir)
        assertEquals(TaskOutcome.SUCCESS, afterDelete.task(":kspKotlin")?.outcome)
        val afterDeleteFiles = generatedMarkdowns(projectDir)
        assertFalse(afterDeleteFiles.containsKey("pkg/commands/RemovePackage_table.md"))
        assertEquals(
            setOf(
                "order-kdoc.md",
                "order-overview.md",
                "pkg/commands/AddPackage_table.md",
                "pkg/events/PackageWasAdded_table.md",
                "pkg/models/Order_table.md",
            ),
            afterDeleteFiles.keys,
        )

        // 5. Edit ONLY pkg/commands/doc.kt -> incremental KSP run regenerates command markdowns with new config
        writeSource(
            projectDir,
            "pkg/commands/doc.kt",
            """
            @file:K2DMarkdownClassTable(
                symbolSelector = K2DSymbolSelectorAnnotation(),
                configuration = K2DMarkdownClassTableConfiguration(showClassProperties = false),
            )

            package pkg.commands

            import com.glureau.k2d.K2DMarkdownClassTable
            import com.glureau.k2d.K2DMarkdownClassTableConfiguration
            import com.glureau.k2d.K2DSymbolSelectorAnnotation
            """.trimIndent()
        )
        val afterDocEdit = runKsp(projectDir)
        assertEquals(TaskOutcome.SUCCESS, afterDocEdit.task(":kspKotlin")?.outcome)
        val afterDocEditFiles = generatedMarkdowns(projectDir)
        assertEquals(
            setOf(
                "order-kdoc.md",
                "order-overview.md",
                "pkg/commands/AddPackage_table.md",
                "pkg/events/PackageWasAdded_table.md",
                "pkg/models/Order_table.md",
            ),
            afterDocEditFiles.keys,
        )
        assertFalse(afterDocEditFiles.getValue("pkg/commands/AddPackage_table.md").contains("| Name"))
    }
}
