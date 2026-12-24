package fit.daft.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * Enforces the strict module layering and crypto/platform boundary rules ported
 * from the repository's `scripts/lint-boundaries.mjs` plus KMP-specific rules
 * (e.g., never registering `BouncyCastleProvider`, isolating MapLibre and Kable).
 */
class DaftBoundariesPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        val task = target.tasks.register("checkArchitectureBoundaries", DaftBoundaryCheckTask::class.java) {
            group = "verification"
            description = "Verifies module dependency boundaries and forbidden import/API rules across kmp/."
            projectRootPath.set(target.layout.projectDirectory.asFile.absolutePath)
            sourceFiles.from(
                target.fileTree(target.layout.projectDirectory) {
                    include("**/src/**/*.kt", "**/src/**/*.java")
                    exclude("**/build/**", ".gradle/**", ".kotlin/**", "build-logic/**", "test-fixtures/**")
                },
            )
            dependencyViolations.set(target.provider { collectDependencyViolations(target) })
        }

        target.tasks.matching { it.name == "check" }.configureEach {
            dependsOn(task)
        }
    }

    private fun collectDependencyViolations(root: Project): List<String> {
        val violations = mutableListOf<String>()
        val forbiddenForPureDomain = setOf(
            ":core:storage",
            ":core:hardware",
            ":core:sync",
            ":core:connectors",
            ":core:ai",
        )
        val forbiddenForProtocol = setOf(
            ":core:storage",
            ":core:hardware",
            ":core:sync",
            ":core:connectors",
            ":core:ai",
        )

        // Only the app shells may pull several feature modules together (navigation + DI wiring).
        val multiFeatureAllowed = setOf(":app:shared", ":app:android", ":app:desktop")

        root.subprojects.forEach { proj ->
            val path = proj.path
            val projectDeps = proj.configurations
                .filter { cfg ->
                    val n = cfg.name.lowercase()
                    (n.contains("implementation") || n.contains("api") || n.contains("compileonly") || n.contains("runtimeonly")) &&
                        !n.contains("test")
                }
                .flatMap { cfg ->
                    cfg.dependencies.filterIsInstance<ProjectDependency>().map { cfg.name to it.path }
                }
                .distinct()

            val featureDeps = projectDeps.map { it.second }.filter { it.startsWith(":feature:") }.toSet()
            if (path !in multiFeatureAllowed && featureDeps.size > 1) {
                violations += "$path: only ${multiFeatureAllowed.joinToString()} may depend on multiple :feature:* modules, found ${featureDeps.sorted().joinToString()}"
            }
            if (path == ":app:shared" && projectDeps.any { it.second.startsWith(":app:") }) {
                violations += "$path: :app:shared must not depend on platform app modules"
            }

            for ((cfgName, depPath) in projectDeps) {
                when {
                    path == ":core:domain" || path == ":core:fit" -> {
                        if (depPath in forbiddenForPureDomain ||
                            depPath.startsWith(":ui:") ||
                            depPath.startsWith(":feature:") ||
                            depPath.startsWith(":app:")
                        ) {
                            violations += "$path ($cfgName): pure module cannot depend on $depPath"
                        }
                    }

                    path == ":core:training" -> {
                        if (depPath != ":core:domain" && depPath != ":core:fit") {
                            violations += "$path ($cfgName): :core:training may only depend on :core:domain and :core:fit, found $depPath"
                        }
                    }

                    path == ":core:protocol" -> {
                        if (depPath in forbiddenForProtocol ||
                            depPath.startsWith(":ui:") ||
                            depPath.startsWith(":feature:") ||
                            depPath.startsWith(":app:")
                        ) {
                            violations += "$path ($cfgName): :core:protocol cannot depend on $depPath"
                        }
                    }

                    path == ":core:storage" -> {
                        val allowed = setOf(":core:domain", ":core:fit", ":core:protocol", ":core:training")
                        if (depPath !in allowed) {
                            violations += "$path ($cfgName): :core:storage may only depend on ${allowed.joinToString()}, found $depPath"
                        }
                    }

                    path == ":core:hardware" -> {
                        val allowed = setOf(":core:domain", ":core:training")
                        if (depPath !in allowed) {
                            violations += "$path ($cfgName): :core:hardware may only depend on ${allowed.joinToString()}, found $depPath"
                        }
                    }

                    path == ":core:sync" -> {
                        val allowed = setOf(":core:domain", ":core:fit", ":core:protocol", ":core:training", ":core:storage")
                        if (depPath !in allowed) {
                            violations += "$path ($cfgName): :core:sync may only depend on ${allowed.joinToString()}, found $depPath"
                        }
                    }

                    path == ":core:connectors" -> {
                        val allowed = setOf(":core:domain", ":core:fit", ":core:training", ":core:storage")
                        if (depPath !in allowed) {
                            violations += "$path ($cfgName): :core:connectors may only depend on ${allowed.joinToString()}, found $depPath"
                        }
                    }

                    path == ":core:ai" -> {
                        val allowed = setOf(":core:domain", ":core:training", ":core:storage")
                        if (depPath !in allowed) {
                            violations += "$path ($cfgName): :core:ai may only depend on ${allowed.joinToString()}, found $depPath"
                        }
                    }

                    path == ":feature:ride" -> {
                        val allowed = setOf(
                            ":core:domain",
                            ":core:fit",
                            ":core:training",
                            ":core:storage",
                            ":core:hardware",
                            ":ui:designsystem",
                            ":ui:charts",
                            ":ui:maps",
                        )
                        if (depPath !in allowed) {
                            violations += "$path ($cfgName): :feature:ride may only depend on ${allowed.joinToString()}, found $depPath"
                        }
                    }

                    path == ":feature:devices" -> {
                        val allowed = setOf(
                            ":core:domain",
                            ":core:training",
                            ":core:storage",
                            ":core:hardware",
                            ":ui:designsystem",
                        )
                        if (depPath !in allowed) {
                            violations += "$path ($cfgName): :feature:devices may only depend on ${allowed.joinToString()}, found $depPath"
                        }
                    }

                    path == ":feature:training" -> {
                        val allowed = setOf(
                            ":core:domain",
                            ":core:fit",
                            ":core:training",
                            ":core:storage",
                            ":ui:designsystem",
                            ":ui:charts",
                            // The map on the feed's cards.
                            ":ui:maps",
                        )
                        if (depPath !in allowed) {
                            violations += "$path ($cfgName): :feature:training may only depend on ${allowed.joinToString()}, found $depPath"
                        }
                    }

                    path == ":feature:analysis" -> {
                        val allowed = setOf(
                            ":core:domain",
                            ":core:fit",
                            ":core:training",
                            ":core:storage",
                            ":ui:designsystem",
                            ":ui:charts",
                            ":ui:maps",
                        )
                        if (depPath !in allowed) {
                            violations += "$path ($cfgName): :feature:analysis may only depend on ${allowed.joinToString()}, found $depPath"
                        }
                    }

                    path == ":feature:social" -> {
                        val allowed = setOf(
                            ":core:domain",
                            ":core:protocol",
                            ":core:training",
                            ":core:storage",
                            ":core:sync",
                            ":ui:designsystem",
                            ":ui:charts",
                            ":ui:maps",
                        )
                        if (depPath !in allowed) {
                            violations += "$path ($cfgName): :feature:social may only depend on ${allowed.joinToString()}, found $depPath"
                        }
                    }

                    path == ":feature:settings" -> {
                        val allowed = setOf(
                            ":core:domain",
                            ":core:protocol",
                            ":core:training",
                            ":core:storage",
                            ":core:sync",
                            ":core:connectors",
                            ":core:ai",
                            ":ui:designsystem",
                            // Map style settings (Appearance) use the basemap model.
                            ":ui:maps",
                        )
                        if (depPath !in allowed) {
                            violations += "$path ($cfgName): :feature:settings may only depend on ${allowed.joinToString()}, found $depPath"
                        }
                    }

                    path.startsWith(":feature:") -> {
                        if (depPath.startsWith(":feature:") && depPath != path) {
                            violations += "$path ($cfgName): feature modules must not depend on other feature modules ($depPath)"
                        }
                    }
                }
            }
        }
        return violations
    }
}

abstract class DaftBoundaryCheckTask : DefaultTask() {
    @get:Input
    abstract val projectRootPath: Property<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceFiles: ConfigurableFileCollection

    @get:Input
    abstract val dependencyViolations: ListProperty<String>

    private data class Rule(val regex: Regex, val message: String)

    @TaskAction
    fun verify() {
        val root = File(projectRootPath.get())
        val violations = mutableListOf<String>()
        violations.addAll(dependencyViolations.get())

        val globalRules = listOf(
            Rule(Regex("""\bBouncyCastleProvider\b"""), "BouncyCastleProvider is forbidden; use lightweight org.bouncycastle.crypto.* APIs directly"),
            Rule(Regex("""\bSecurity\s*\.\s*addProvider\s*\("""), "Security.addProvider(...) is forbidden"),
            Rule(Regex("""\bSecurity\s*\.\s*insertProviderAt\s*\("""), "Security.insertProviderAt(...) is forbidden"),
        )

        val pureCommonImportPrefixes = listOf(
            "android.",
            "androidx.",
            "java.io.",
            "java.nio.",
            "java.net.",
            "java.sql.",
            "javax.",
            "io.ktor.",
            "com.juul.kable.",
            "org.bouncycastle.",
            "fr.acinq.secp256k1.",
            "org.jetbrains.compose.",
            "org.maplibre.",
        )

        val protocolCommonImportPrefixes = listOf(
            "android.",
            "androidx.room.",
            "androidx.compose.",
            "java.io.",
            "java.net.",
            "io.ktor.",
            "com.juul.kable.",
            "org.bouncycastle.",
            "fr.acinq.secp256k1.",
        )

        val filesToScan = sourceFiles.files.sortedBy { it.path }

        for (file in filesToScan) {
            val rel = file.relativeTo(root).path.replace(File.separatorChar, '/')
            val strippedLines = stripCommentsAndStrings(file.readText()).lines()
            val commentOnlyStrippedLines = stripCommentsOnly(file.readText()).lines()

            // Global rules across all source sets (code-only lines to avoid flagging prose comments)
            for ((idx, line) in strippedLines.withIndex()) {
                for (rule in globalRules) {
                    if (rule.regex.containsMatchIn(line)) {
                        violations += "$rel:${idx + 1}: ${rule.message}"
                    }
                }
            }

            val isPureCommon = rel.startsWith("core/domain/src/commonMain/") ||
                rel.startsWith("core/fit/src/commonMain/") ||
                rel.startsWith("core/training/src/commonMain/")
            val isProtocolCommon = rel.startsWith("core/protocol/src/commonMain/")
            val isHardwareCommon = rel.startsWith("core/hardware/src/commonMain/")
            val isMapsModule = rel.startsWith("ui/maps/")
            val isHardwarePlatform = rel.startsWith("core/hardware/") && !isHardwareCommon

            for ((idx, line) in commentOnlyStrippedLines.withIndex()) {
                val trimmed = line.trim()
                if (!trimmed.startsWith("import ")) continue
                val imported = trimmed.removePrefix("import ").trim().removeSuffix(";")

                if (isPureCommon) {
                    for (prefix in pureCommonImportPrefixes) {
                        if (imported.startsWith(prefix)) {
                            violations += "$rel:${idx + 1}: forbidden import `$imported` in pure commonMain module"
                        }
                    }
                }
                if (isProtocolCommon) {
                    for (prefix in protocolCommonImportPrefixes) {
                        if (imported.startsWith(prefix)) {
                            violations += "$rel:${idx + 1}: forbidden import `$imported` in :core:protocol commonMain (move crypto/platform APIs to actuals)"
                        }
                    }
                }
                if (!isMapsModule && imported.startsWith("org.maplibre.")) {
                    violations += "$rel:${idx + 1}: org.maplibre.* imports are restricted to :ui:maps (found `$imported`)"
                }
                if (!isHardwarePlatform && imported.startsWith("com.juul.kable.")) {
                    violations += "$rel:${idx + 1}: com.juul.kable.* imports are restricted to :core:hardware platform source sets (found `$imported`)"
                }
            }
        }

        if (violations.isNotEmpty()) {
            val report = violations.joinToString("\n") { "  - $it" }
            throw GradleException("Architecture boundary check failed (${violations.size} violation(s)):\n$report")
        }
        logger.lifecycle("Architecture boundary check passed (${filesToScan.size} source files scanned, 0 violations).")
    }

    private fun stripCommentsOnly(src: String): String = strip(src, keepStrings = true)
    private fun stripCommentsAndStrings(src: String): String = strip(src, keepStrings = false)

    private fun strip(src: String, keepStrings: Boolean): String {
        val out = StringBuilder(src.length)
        var i = 0
        var mode = 0 // 0=code, 1=line, 2=block, 3=string, 4=char, 5=triple
        while (i < src.length) {
            val c = src[i]
            val n = if (i + 1 < src.length) src[i + 1] else '\u0000'
            when (mode) {
                1 -> {
                    if (c == '\n') {
                        mode = 0
                        out.append('\n')
                    }
                    i++
                }
                2 -> {
                    if (c == '*' && n == '/') {
                        mode = 0
                        out.append(' ')
                        i += 2
                    } else {
                        if (c == '\n') out.append('\n')
                        i++
                    }
                }
                3 -> {
                    if (c == '\\' && i + 1 < src.length) {
                        if (keepStrings) out.append(c).append(n)
                        else if (n == '\n') out.append('\n')
                        i += 2
                    } else if (c == '"') {
                        mode = 0
                        if (keepStrings) out.append(c)
                        i++
                    } else {
                        if (keepStrings) out.append(c)
                        else if (c == '\n') out.append('\n')
                        i++
                    }
                }
                4 -> {
                    if (c == '\\' && i + 1 < src.length) {
                        if (keepStrings) out.append(c).append(n)
                        i += 2
                    } else if (c == '\'') {
                        mode = 0
                        if (keepStrings) out.append(c)
                        i++
                    } else {
                        if (keepStrings) out.append(c)
                        i++
                    }
                }
                5 -> {
                    if (c == '"' && i + 2 < src.length && src[i + 1] == '"' && src[i + 2] == '"') {
                        mode = 0
                        if (keepStrings) out.append("\"\"\"")
                        i += 3
                    } else {
                        if (keepStrings) out.append(c)
                        else if (c == '\n') out.append('\n')
                        i++
                    }
                }
                else -> {
                    when {
                        c == '/' && n == '/' -> { mode = 1; i += 2 }
                        c == '/' && n == '*' -> { mode = 2; i += 2 }
                        c == '"' && i + 2 < src.length && src[i + 1] == '"' && src[i + 2] == '"' -> {
                            mode = 5
                            if (keepStrings) out.append("\"\"\"")
                            i += 3
                        }
                        c == '"' -> {
                            mode = 3
                            if (keepStrings) out.append(c)
                            i++
                        }
                        c == '\'' -> {
                            mode = 4
                            if (keepStrings) out.append(c)
                            i++
                        }
                        else -> {
                            out.append(c)
                            i++
                        }
                    }
                }
            }
        }
        return out.toString()
    }
}
