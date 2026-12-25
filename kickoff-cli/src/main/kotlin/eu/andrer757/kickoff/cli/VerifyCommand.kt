package eu.andrer757.kickoff.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

@Serializable
data class VerifyDiagnostic(
    val tool: String,
    val file: String? = null,
    val line: Int? = null,
    val message: String,
)

@Serializable
data class VerifyResult(
    val status: String,
    val exitCode: Int,
    val command: List<String> = emptyList(),
    val durationMs: Long = 0,
    val archCheckPassed: Boolean = true,
    val failedTasks: List<String> = emptyList(),
    val diagnostics: List<VerifyDiagnostic> = emptyList(),
    val summary: String,
)

object ProjectVerifier {

    data class CommandOutput(
        val exitCode: Int,
        val output: String,
    )

    private val validModes = setOf("quick", "full", "arch")
    private val modulePathRegex = Regex("""^:[a-zA-Z0-9:_-]+$""")

    private val failedTaskRegex = Regex("""^> Task (:\S+) FAILED""")
    private val kotlinErrorUriRegex = Regex("""^e:\s+(?:file://)?(.+?\.kts?):(\d+):\d+\s+(.+)$""")
    private val kotlinErrorParenRegex = Regex("""^e:\s+(.+?\.kts?):\s*\((\d+),\s*\d+\):\s*(.+)$""")
    private val detektErrorRegex = Regex("""^(.+?\.kt):(\d+):\d+:\s+(.+\[.+\])$""")
    private val lintErrorRegex = Regex("""^(.+?):(\d+):\s+Error:\s+(.+)$""")
    private val junitFailRegex = Regex("""^([A-Za-z0-9_.$-]+ > .+) FAILED$""")

    fun verify(
        projectRoot: File,
        module: String? = null,
        mode: String = "quick",
        skipArch: Boolean = false,
        maxDiagnostics: Int = 30,
        runner: (File, List<String>) -> CommandOutput = ::executeProcess,
    ): VerifyResult {
        val startMs = System.currentTimeMillis()
        val normalizedMode = mode.trim().lowercase()
        if (normalizedMode !in validModes) {
            return VerifyResult(
                status = "error",
                exitCode = 1,
                durationMs = System.currentTimeMillis() - startMs,
                archCheckPassed = true,
                summary = "Invalid mode '$mode'. Allowed values: quick, full, arch.",
            )
        }

        val normalizedModule = module?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedModule != null && !modulePathRegex.matches(normalizedModule)) {
            return VerifyResult(
                status = "error",
                exitCode = 1,
                durationMs = System.currentTimeMillis() - startMs,
                archCheckPassed = true,
                summary = "Invalid module path '$normalizedModule'. Expected Gradle path like ':feature:home'.",
            )
        }

        val diagnostics = mutableListOf<VerifyDiagnostic>()
        var archPassed = true
        if (!skipArch) {
            val archResult = ArchChecker.check(projectRoot)
            archPassed = archResult.status == "success"
            if (!archPassed) {
                if (archResult.violations.isEmpty()) {
                    diagnostics.add(
                        VerifyDiagnostic(
                            tool = "arch-check",
                            message = "Architecture check failed (settings.gradle.kts missing or unreadable).",
                        )
                    )
                } else {
                    archResult.violations.forEach { v ->
                        val relFile = runCatching {
                            File(v.file).relativeTo(projectRoot).path
                        }.getOrDefault(v.file)
                        diagnostics.add(
                            VerifyDiagnostic(
                                tool = "arch-check",
                                file = relFile,
                                message = "[${v.module} -> ${v.targetModule}] ${v.rule}",
                            )
                        )
                    }
                }
            }
        }

        if (normalizedMode == "arch") {
            val capped = diagnostics.take(maxDiagnostics)
            val exitCode = if (archPassed) 0 else 1
            return VerifyResult(
                status = if (archPassed) "success" else "failure",
                exitCode = exitCode,
                durationMs = System.currentTimeMillis() - startMs,
                archCheckPassed = archPassed,
                diagnostics = capped,
                summary = if (archPassed) {
                    "Architecture check passed."
                } else {
                    "Architecture check failed with ${diagnostics.size} violation(s)."
                },
            )
        }

        val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("win")
        val gradlewName = if (isWindows) "gradlew.bat" else "gradlew"
        val gradlewFile = File(projectRoot, gradlewName)
        if (!gradlewFile.exists()) {
            return VerifyResult(
                status = "error",
                exitCode = 1,
                durationMs = System.currentTimeMillis() - startMs,
                archCheckPassed = archPassed,
                diagnostics = diagnostics.take(maxDiagnostics),
                summary = "Gradle wrapper '$gradlewName' not found in ${projectRoot.absolutePath}.",
            )
        }

        val tasks = buildTasks(normalizedModule, normalizedMode)
        val gradleCmd = listOf(if (isWindows) gradlewName else "./$gradlewName") +
            tasks +
            listOf("--console=plain", "--no-daemon", "--continue")

        val cmdOutput = runner(projectRoot, gradleCmd)
        val (failedTasks, parsedDiagnostics) = parseGradleOutput(
            output = cmdOutput.output,
            projectRoot = projectRoot,
            maxDiagnostics = maxDiagnostics,
            includeFallback = cmdOutput.exitCode != 0,
        )

        val mergedDiagnostics = (diagnostics + parsedDiagnostics).distinct().take(maxDiagnostics)
        val passed = archPassed && cmdOutput.exitCode == 0
        val finalExitCode = if (passed) 0 else if (cmdOutput.exitCode != 0) cmdOutput.exitCode else 1

        val summary = if (passed) {
            "Verification passed (${tasks.joinToString(", ")})."
        } else {
            val parts = mutableListOf<String>()
            if (!archPassed) parts.add("arch-check failed")
            if (failedTasks.isNotEmpty()) parts.add("${failedTasks.size} failed task(s): ${failedTasks.joinToString(", ")}")
            if (mergedDiagnostics.isNotEmpty()) parts.add("${mergedDiagnostics.size} diagnostic(s)")
            if (parts.isEmpty()) "Verification failed (exit code $finalExitCode)." else "Verification failed: ${parts.joinToString("; ")}."
        }

        return VerifyResult(
            status = if (passed) "success" else "failure",
            exitCode = finalExitCode,
            command = gradleCmd,
            durationMs = System.currentTimeMillis() - startMs,
            archCheckPassed = archPassed,
            failedTasks = failedTasks,
            diagnostics = mergedDiagnostics,
            summary = summary,
        )
    }

    private fun buildTasks(module: String?, mode: String): List<String> {
        val baseTasks = if (mode == "full") {
            listOf("check")
        } else {
            listOf("testDebugUnitTest", "detekt", "spotlessCheck")
        }
        return if (module != null) baseTasks.map { "$module:$it" } else baseTasks
    }

    internal fun parseGradleOutput(
        output: String,
        projectRoot: File? = null,
        maxDiagnostics: Int = 30,
        includeFallback: Boolean = true,
    ): Pair<List<String>, List<VerifyDiagnostic>> {
        val failedTasks = linkedSetOf<String>()
        val diagnostics = linkedSetOf<VerifyDiagnostic>()
        val lines = output.replace("\r\n", "\n").lines()

        fun normalizePath(rawPath: String): String {
            val cleaned = rawPath.removePrefix("file://").trim()
            return if (projectRoot != null) {
                val f = File(cleaned)
                if (f.isAbsolute) {
                    runCatching { f.relativeTo(projectRoot).path }.getOrDefault(cleaned)
                } else {
                    cleaned
                }
            } else {
                cleaned
            }
        }

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()

            failedTaskRegex.find(trimmed)?.let {
                failedTasks.add(it.groupValues[1])
                i++
                continue
            }

            if (trimmed.startsWith("The following files had format violations:")) {
                var j = i + 1
                var count = 0
                while (j < lines.size && count < 10) {
                    val fileLine = lines[j].trim()
                    if (fileLine.isEmpty()) {
                        j++
                        continue
                    }
                    if (fileLine.startsWith(">") || fileLine.startsWith("*") || fileLine.startsWith("Run '") || fileLine.startsWith("Violations")) {
                        break
                    }
                    if (fileLine.endsWith(".kt") || fileLine.endsWith(".kts")) {
                        diagnostics.add(
                            VerifyDiagnostic(
                                tool = "spotless",
                                file = normalizePath(fileLine),
                                message = "Format violation. Run ./gradlew spotlessApply",
                            )
                        )
                        count++
                    }
                    j++
                }
                i = j
                continue
            }

            kotlinErrorUriRegex.find(trimmed)?.let { m ->
                diagnostics.add(
                    VerifyDiagnostic(
                        tool = "kotlinc",
                        file = normalizePath(m.groupValues[1]),
                        line = m.groupValues[2].toIntOrNull(),
                        message = m.groupValues[3].trim(),
                    )
                )
                i++
                continue
            }

            kotlinErrorParenRegex.find(trimmed)?.let { m ->
                diagnostics.add(
                    VerifyDiagnostic(
                        tool = "kotlinc",
                        file = normalizePath(m.groupValues[1]),
                        line = m.groupValues[2].toIntOrNull(),
                        message = m.groupValues[3].trim(),
                    )
                )
                i++
                continue
            }

            lintErrorRegex.find(trimmed)?.let { m ->
                diagnostics.add(
                    VerifyDiagnostic(
                        tool = "lint",
                        file = normalizePath(m.groupValues[1]),
                        line = m.groupValues[2].toIntOrNull(),
                        message = m.groupValues[3].trim(),
                    )
                )
                i++
                continue
            }

            detektErrorRegex.find(trimmed)?.let { m ->
                diagnostics.add(
                    VerifyDiagnostic(
                        tool = "detekt",
                        file = normalizePath(m.groupValues[1]),
                        line = m.groupValues[2].toIntOrNull(),
                        message = m.groupValues[3].trim(),
                    )
                )
                i++
                continue
            }

            junitFailRegex.find(trimmed)?.let { m ->
                val testName = m.groupValues[1].trim()
                val detail = lines.getOrNull(i + 1)
                    ?.takeIf { it.isNotBlank() && (it.startsWith(" ") || it.startsWith("\t")) }
                    ?.trim()
                val msg = if (detail != null) "$testName: $detail" else testName
                diagnostics.add(
                    VerifyDiagnostic(
                        tool = "junit",
                        message = msg,
                    )
                )
                i++
                continue
            }

            i++
        }

        if (includeFallback && diagnostics.isEmpty()) {
            val whatIdx = lines.indexOfFirst { it.trim() == "* What went wrong:" }
            if (whatIdx != -1) {
                var j = whatIdx + 1
                var captured = 0
                while (j < lines.size && captured < 10) {
                    val l = lines[j].trim()
                    if (l.startsWith("* Try:") || l.startsWith("* Exception is:") || l.startsWith("BUILD FAILED")) {
                        break
                    }
                    if (l.isNotEmpty()) {
                        diagnostics.add(VerifyDiagnostic(tool = "gradle", message = l))
                        captured++
                    }
                    j++
                }
            }
        }

        return failedTasks.toList() to diagnostics.toList().take(maxDiagnostics)
    }

    private fun executeProcess(dir: File, command: List<String>): CommandOutput {
        return try {
            val process = ProcessBuilder(command)
                .directory(dir)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val exitCode = process.waitFor()
            CommandOutput(exitCode = exitCode, output = output)
        } catch (e: IOException) {
            CommandOutput(exitCode = 1, output = "* What went wrong:\nFailed to execute '${command.joinToString(" ")}': ${e.message}")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            CommandOutput(exitCode = 1, output = "* What went wrong:\nVerification process interrupted.")
        }
    }
}

class VerifyCommand : CliktCommand(name = "verify") {
    private val projectDir by option("-d", "--project-dir", help = "Project root directory").default("")
    private val module by option("-m", "--module", help = "Optional Gradle module path (e.g. :feature:home)").default("")
    private val mode by option("--mode", help = "Verification mode: quick (default), full (check), arch (arch-check only)").default("quick")
    private val skipArch by option("--skip-arch", help = "Skip static arch-check step").flag(default = false)
    private val json by option("--json", help = "Output compact machine-readable JSON").flag(default = false)

    private val compactJson = Json { prettyPrint = false }

    override fun run() {
        val root = if (projectDir.isNotBlank()) File(projectDir) else ProjectUtils.findProjectRoot()
        if (root == null || !root.exists()) {
            val res = VerifyResult(
                status = "error",
                exitCode = 1,
                summary = "Could not find a Kickoff project (settings.gradle.kts missing).",
            )
            if (json) echo(compactJson.encodeToString(res)) else echo(" Error: ${res.summary}", err = true)
            throw ProgramResult(1)
        }

        val result = ProjectVerifier.verify(
            projectRoot = root,
            module = module.ifBlank { null },
            mode = mode,
            skipArch = skipArch,
        )

        if (json) {
            echo(compactJson.encodeToString(result))
        } else {
            echo(" ${result.summary} (${result.durationMs}ms)")
            if (result.diagnostics.isNotEmpty()) {
                result.diagnostics.forEach { d ->
                    val loc = listOfNotNull(d.file, d.line?.toString()).joinToString(":")
                    val prefix = if (loc.isNotEmpty()) "[${d.tool}] $loc" else "[${d.tool}]"
                    echo("   • $prefix — ${d.message}", err = true)
                }
            }
        }

        if (result.status != "success") {
            throw ProgramResult(1)
        }
    }
}
