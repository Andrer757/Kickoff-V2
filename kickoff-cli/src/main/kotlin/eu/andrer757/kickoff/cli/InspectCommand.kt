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

@Serializable
data class ModuleSummary(
    val path: String,
    val internalDeps: List<String> = emptyList(),
)

@Serializable
data class EntitySummary(
    val name: String,
    val fields: List<String> = emptyList(),
    val hasDao: Boolean = false,
    val hasRepository: Boolean = false,
    val hasFake: Boolean = false,
)

@Serializable
data class ProjectMap(
    val status: String,
    val projectName: String = "",
    val projectType: String = "",
    val packageName: String = "",
    val databaseVersion: Int? = null,
    val modules: List<ModuleSummary> = emptyList(),
    val entities: List<EntitySummary> = emptyList(),
    val routes: List<String> = emptyList(),
    val catalogLibraries: List<String> = emptyList(),
    val message: String? = null,
)

object ProjectInspector {

    private val rootNameRegex = Regex("""rootProject\.name\s*=\s*"([^"]+)"""")
    private val includeBlockRegex = Regex("""include\(([^)]+)\)""")
    private val stringLiteralRegex = Regex(""""([^"]+)"""")
    private val projectDepRegex = Regex("""project\("([^"]+)"\)""")
    private val dbVersionRegex = Regex("""@Database\([^)]*\bversion\s*=\s*(\d+)""")
    private val dataClassRegex = Regex("""data\s+class\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(([^)]*)\)""")
    private val fieldRegex = Regex("""\b(?:val|var)\s+([A-Za-z_][A-Za-z0-9_]*)\s*:\s*([A-Za-z0-9_.?]+(?:<[^>]+>\??)?)""")
    private val serializableRouteRegex = Regex("""@Serializable\s+(?:data\s+)?(?:object|class)\s+([A-Za-z_][A-Za-z0-9_]*)""")
    private val navKeyRouteRegex = Regex("""\b(?:data\s+)?(?:object|class)\s+([A-Za-z_][A-Za-z0-9_]*Route)\b[^:\n]*:\s*NavKey\b""")
    private val tomlSectionRegex = Regex("""^\[([A-Za-z0-9_.-]+)\]\s*$""")
    private val tomlKeyRegex = Regex("""^([A-Za-z0-9_.-]+)\s*=""")

    fun inspect(projectRoot: File): ProjectMap {
        val settingsFile = File(projectRoot, "settings.gradle.kts")
        if (!settingsFile.exists()) {
            return ProjectMap(
                status = "error",
                message = "Could not find a Kickoff project (settings.gradle.kts missing).",
            )
        }

        val settingsText = ProjectUtils.stripKotlinComments(settingsFile.readText(Charsets.UTF_8))
        val projectName = rootNameRegex.find(settingsText)?.groupValues?.get(1) ?: projectRoot.name
        val isSdk = ProjectUtils.isSdkProject(projectRoot)
        val projectType = if (isSdk) "sdk" else "app"
        val packageName = ProjectUtils.detectPackageName(projectRoot) ?: ""

        val modulePaths = includeBlockRegex.findAll(settingsText)
            .flatMap { block -> stringLiteralRegex.findAll(block.groupValues[1]).map { it.groupValues[1] } }
            .distinct()
            .sorted()
            .toList()

        val modules = modulePaths.map { mod ->
            val relPath = mod.removePrefix(":").replace(':', File.separatorChar)
            val buildFile = File(projectRoot, "$relPath/build.gradle.kts")
            val deps = if (buildFile.exists()) {
                val content = ProjectUtils.stripKotlinComments(buildFile.readText(Charsets.UTF_8))
                projectDepRegex.findAll(content)
                    .map { it.groupValues[1] }
                    .filter { it != mod }
                    .toSortedSet()
                    .toList()
            } else {
                emptyList()
            }
            ModuleSummary(path = mod, internalDeps = deps)
        }

        var databaseVersion: Int? = null
        val entities = mutableListOf<EntitySummary>()
        val routes = sortedSetOf<String>()

        if (!isSdk) {
            val dbFiles = findKotlinFiles(File(projectRoot, "core/database/src/main/kotlin"))
            val appDbFile = dbFiles.firstOrNull { it.name == "AppDatabase.kt" }
            val appDbText = appDbFile?.readText(Charsets.UTF_8).orEmpty()
            databaseVersion = dbVersionRegex.find(appDbText)?.groupValues?.get(1)?.toIntOrNull()

            val dbFileNames = dbFiles.map { it.name }.toSet()
            val dataFileNames = findKotlinFiles(File(projectRoot, "core/data/src/main/kotlin")).map { it.name }.toSet()
            val testingFileNames = findKotlinFiles(File(projectRoot, "core/testing/src/main/kotlin")).map { it.name }.toSet()

            val modelFiles = findKotlinFiles(File(projectRoot, "core/model/src/main/kotlin"))
            for (modelFile in modelFiles.sortedBy { it.name }) {
                val content = ProjectUtils.stripKotlinComments(modelFile.readText(Charsets.UTF_8))
                for (match in dataClassRegex.findAll(content)) {
                    val entityName = match.groupValues[1]
                    val paramsBlock = match.groupValues[2]
                    val fields = fieldRegex.findAll(paramsBlock)
                        .map { "${it.groupValues[1]}:${it.groupValues[2].trim()}" }
                        .toList()
                    val hasDao = "${entityName}Dao.kt" in dbFileNames ||
                        Regex("""\binterface\s+${Regex.escape(entityName)}Dao\b""").containsMatchIn(appDbText)
                    val hasRepo = "${entityName}Repository.kt" in dataFileNames
                    val hasFake = "Fake${entityName}Repository.kt" in testingFileNames
                    entities.add(
                        EntitySummary(
                            name = entityName,
                            fields = fields,
                            hasDao = hasDao,
                            hasRepository = hasRepo,
                            hasFake = hasFake,
                        )
                    )
                }
            }

            val featureDir = File(projectRoot, "feature")
            if (featureDir.isDirectory) {
                featureDir.listFiles { f -> f.isDirectory }?.sortedBy { it.name }?.forEach { modDir ->
                    findKotlinFiles(File(modDir, "src/main/kotlin")).forEach { ktFile ->
                        val content = ProjectUtils.stripKotlinComments(ktFile.readText(Charsets.UTF_8))
                        navKeyRouteRegex.findAll(content).forEach { routes.add(it.groupValues[1]) }
                        serializableRouteRegex.findAll(content)
                            .map { it.groupValues[1] }
                            .filter { it.endsWith("Route") }
                            .forEach { routes.add(it) }
                    }
                }
            }
        }

        val catalogLibraries = parseCatalogLibraries(File(projectRoot, "gradle/libs.versions.toml"))

        return ProjectMap(
            status = "success",
            projectName = projectName,
            projectType = projectType,
            packageName = packageName,
            databaseVersion = databaseVersion,
            modules = modules,
            entities = entities.sortedBy { it.name },
            routes = routes.toList(),
            catalogLibraries = catalogLibraries,
        )
    }

    private fun findKotlinFiles(dir: File): List<File> {
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        return dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    private fun parseCatalogLibraries(catalogFile: File): List<String> {
        if (!catalogFile.exists()) return emptyList()
        val libs = sortedSetOf<String>()
        var inLibraries = false
        for (rawLine in catalogFile.readLines(Charsets.UTF_8)) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val sectionMatch = tomlSectionRegex.matchEntire(line)
            if (sectionMatch != null) {
                inLibraries = sectionMatch.groupValues[1] == "libraries"
                continue
            }
            if (inLibraries) {
                tomlKeyRegex.find(line)?.let { libs.add(it.groupValues[1]) }
            }
        }
        return libs.toList()
    }
}

class InspectCommand : CliktCommand(name = "inspect") {
    private val projectDir by option("-d", "--project-dir", help = "Project root directory").default("")
    private val json by option("--json", help = "Output compact machine-readable JSON").flag(default = false)

    private val compactJson = Json { prettyPrint = false }

    override fun run() {
        val root = if (projectDir.isNotBlank()) File(projectDir) else ProjectUtils.findProjectRoot()
        if (root == null || !root.exists()) {
            val err = ProjectMap(
                status = "error",
                message = "Could not find a Kickoff project (settings.gradle.kts missing).",
            )
            if (json) echo(compactJson.encodeToString(err)) else echo(" Error: ${err.message}", err = true)
            throw ProgramResult(1)
        }

        val map = ProjectInspector.inspect(root)
        if (json) {
            echo(compactJson.encodeToString(map))
        } else if (map.status == "success") {
            echo(" ${map.projectName} (${map.projectType}) — ${map.packageName}")
            if (map.databaseVersion != null) {
                echo(" Database version: ${map.databaseVersion}")
            }
            echo(" Modules (${map.modules.size}):")
            map.modules.forEach { mod ->
                val deps = if (mod.internalDeps.isEmpty()) "" else " -> ${mod.internalDeps.joinToString(", ")}"
                echo("   • ${mod.path}$deps")
            }
            if (map.entities.isNotEmpty()) {
                echo(" Entities (${map.entities.size}):")
                map.entities.forEach { e ->
                    val flags = listOfNotNull(
                        if (e.hasDao) "dao" else null,
                        if (e.hasRepository) "repo" else null,
                        if (e.hasFake) "fake" else null,
                    ).joinToString(",")
                    echo("   • ${e.name}(${e.fields.joinToString(", ")}) [$flags]")
                }
            }
            if (map.routes.isNotEmpty()) {
                echo(" Routes (${map.routes.size}): ${map.routes.joinToString(", ")}")
            }
            echo(" Catalog libraries: ${map.catalogLibraries.size}")
        } else {
            echo(" Error: ${map.message}", err = true)
        }

        if (map.status != "success") {
            throw ProgramResult(1)
        }
    }
}
