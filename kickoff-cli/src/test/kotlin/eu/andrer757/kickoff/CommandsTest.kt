package eu.andrer757.kickoff

import com.github.ajalt.clikt.core.parse
import eu.andrer757.kickoff.cli.ArchChecker
import eu.andrer757.kickoff.cli.DoctorService
import eu.andrer757.kickoff.cli.ProjectInspector
import eu.andrer757.kickoff.cli.ProjectVerifier
import eu.andrer757.kickoff.generator.ProjectGenerator
import eu.andrer757.kickoff.model.ProjectConfig
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CommandsTest {

    private fun getTemplateDir(): File {
        return File("../templates/now-in-android").let {
            if (it.exists()) it else File("templates/now-in-android")
        }
    }

    private fun getSdkTemplateDir(): File {
        return File("../templates/android-sdk").let {
            if (it.exists()) it else File("templates/android-sdk")
        }
    }

    @Test
    fun `arch check passes on clean scaffolded app project`() {
        val tempDir = createTempDirectory("kickoff-arch-test").toFile()
        try {
            val templateDir = getTemplateDir()
            val config = ProjectConfig(
                projectName = "Arch App",
                packageName = "com.test.arch",
                outputDir = tempDir.absolutePath,
                templateDir = templateDir.absolutePath,
                aiEnvironments = setOf("none"),
                gitInit = false
            )

            ProjectGenerator().generate(config)

            val checkResult = ArchChecker.check(tempDir)
            assertEquals("success", checkResult.status)
            assertEquals(0, checkResult.violationsCount)
            assertTrue(checkResult.checkedModules.contains(":app"))
            assertTrue(checkResult.checkedModules.contains(":core:data"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `arch check detects cross-feature dependency in app project`() {
        val tempDir = createTempDirectory("kickoff-arch-fail").toFile()
        try {
            val templateDir = getTemplateDir()
            val config = ProjectConfig(
                projectName = "Arch Fail App",
                packageName = "com.test.archfail",
                outputDir = tempDir.absolutePath,
                templateDir = templateDir.absolutePath,
                aiEnvironments = setOf("none"),
                gitInit = false
            )

            ProjectGenerator().generate(config)

            // Inject illegal cross-feature dependency
            val homeBuild = File(tempDir, "feature/home/build.gradle.kts")
            homeBuild.appendText("\ndependencies { implementation(project(\":feature:settings\")) }\n")

            val checkResult = ArchChecker.check(tempDir)
            assertEquals("failure", checkResult.status)
            assertTrue(checkResult.violations.any { it.rule.contains("Feature modules must never depend on other feature modules") })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `arch check passes on clean scaffolded sdk project`() {
        val tempDir = createTempDirectory("kickoff-arch-sdk").toFile()
        try {
            val sdkTemplateDir = getSdkTemplateDir()
            val config = ProjectConfig(
                projectName = "Arch SDK",
                packageName = "com.test.archsdk",
                outputDir = tempDir.absolutePath,
                templateDir = sdkTemplateDir.absolutePath,
                projectType = "sdk",
                aiEnvironments = setOf("none"),
                gitInit = false
            )

            ProjectGenerator().generate(config)

            val checkResult = ArchChecker.check(tempDir)
            assertEquals("success", checkResult.status)
            assertEquals(0, checkResult.violationsCount)
            assertTrue(checkResult.checkedModules.contains(":sdk-core"))
            assertTrue(checkResult.checkedModules.contains(":sample"))
            assertTrue(File(tempDir, "sdk-testing/src/main/kotlin/com/test/archsdk/sdk/testing/SdkTestRule.kt").exists())
            assertTrue(File(tempDir, "build-logic/quality-verifier/build.gradle.kts").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `doctor service returns non-empty diagnostic report`() {
        val report = DoctorService.diagnose(null)
        assertNotNull(report.status)
        assertTrue(report.items.isNotEmpty())
        assertTrue(report.items.any { it.name == "Java JDK" })
    }

    @Test
    fun `add feature creates feature files and wires navhost`() {
        val tempDir = createTempDirectory("kickoff-add-feature").toFile()
        try {
            val templateDir = getTemplateDir()
            val config = ProjectConfig(
                projectName = "Feature App",
                packageName = "com.test.featureapp",
                outputDir = tempDir.absolutePath,
                templateDir = templateDir.absolutePath,
                aiEnvironments = setOf("none"),
                gitInit = false
            )
            ProjectGenerator().generate(config)

            eu.andrer757.kickoff.cli.AddFeatureCommand().parse(listOf("-n", "profile", "-d", tempDir.absolutePath))

            val featureBuild = File(tempDir, "feature/profile/build.gradle.kts")
            assertTrue(featureBuild.exists(), "feature/profile/build.gradle.kts should exist")

            val screenFile = File(tempDir, "feature/profile/src/main/kotlin/com/test/featureapp/feature/profile/ProfileScreen.kt")
            assertTrue(screenFile.exists(), "ProfileScreen.kt should exist")

            val navFile = File(tempDir, "feature/profile/src/main/kotlin/com/test/featureapp/feature/profile/ProfileRoute.kt")
            assertTrue(navFile.exists(), "ProfileRoute.kt should exist")

            val settingsFile = File(tempDir, "settings.gradle.kts")
            assertTrue(settingsFile.readText().contains(":feature:profile"))

            val appBuild = File(tempDir, "app/build.gradle.kts")
            assertTrue(appBuild.readText().contains(":feature:profile"))

            val mainActivity = File(tempDir, "app/src/main/kotlin/com/test/featureapp/MainActivity.kt")
            assertTrue(mainActivity.readText().contains("ProfileRoute"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `add module creates core module in app and sdk module in sdk`() {
        val tempDirApp = createTempDirectory("kickoff-add-mod-app").toFile()
        val tempDirSdk = createTempDirectory("kickoff-add-mod-sdk").toFile()
        try {
            // App mode
            ProjectGenerator().generate(
                ProjectConfig("App", "com.test.modapp", tempDirApp.absolutePath, getTemplateDir().absolutePath, gitInit = false)
            )
            eu.andrer757.kickoff.cli.AddModuleCommand().parse(listOf("-n", "auth", "-d", tempDirApp.absolutePath))
            assertTrue(File(tempDirApp, "core/auth/build.gradle.kts").exists())
            assertTrue(File(tempDirApp, "settings.gradle.kts").readText().contains(":core:auth"))

            // SDK mode
            ProjectGenerator().generate(
                ProjectConfig("Sdk", "com.test.modsdk", tempDirSdk.absolutePath, getSdkTemplateDir().absolutePath, projectType = "sdk", gitInit = false)
            )
            eu.andrer757.kickoff.cli.AddModuleCommand().parse(listOf("-n", "analytics", "-d", tempDirSdk.absolutePath))
            assertTrue(File(tempDirSdk, "sdk-analytics/build.gradle.kts").exists())
            assertTrue(File(tempDirSdk, "settings.gradle.kts").readText().contains(":sdk-analytics"))
        } finally {
            tempDirApp.deleteRecursively()
            tempDirSdk.deleteRecursively()
        }
    }

    @Test
    fun `add entity scaffolds domain model entity dao and repository`() {
        val tempDir = createTempDirectory("kickoff-add-entity").toFile()
        try {
            ProjectGenerator().generate(
                ProjectConfig("App", "com.test.entityapp", tempDir.absolutePath, getTemplateDir().absolutePath, gitInit = false)
            )
            eu.andrer757.kickoff.cli.AddEntityCommand().parse(listOf("-n", "Product", "-f", "id:String,title:String,price:Double", "-d", tempDir.absolutePath))

            val modelFile = File(tempDir, "core/model/src/main/kotlin/com/test/entityapp/core/model/Product.kt")
            assertTrue(modelFile.exists())
            assertTrue(modelFile.readText().contains("val price: Double"))

            val entityFile = File(tempDir, "core/database/src/main/kotlin/com/test/entityapp/core/database/ProductEntity.kt")
            assertTrue(entityFile.exists())

            val daoFile = File(tempDir, "core/database/src/main/kotlin/com/test/entityapp/core/database/ProductDao.kt")
            assertTrue(daoFile.exists())

            val appDbFile = File(tempDir, "core/database/src/main/kotlin/com/test/entityapp/core/database/AppDatabase.kt")
            assertTrue(appDbFile.readText().contains("ProductEntity::class"))
            assertTrue(appDbFile.readText().contains("fun productDao(): ProductDao"))
            assertTrue(appDbFile.readText().contains("fun providesProductDao"))

            val repoFile = File(tempDir, "core/data/src/main/kotlin/com/test/entityapp/core/data/ProductRepository.kt")
            assertTrue(repoFile.exists())

            val dataModuleFile = File(tempDir, "core/data/src/main/kotlin/com/test/entityapp/core/data/DataModule.kt")
            assertTrue(dataModuleFile.readText().contains("bindsProductRepository"))

            // Duplicate entity without --force must fail
            assertFailsWith<Exception> {
                eu.andrer757.kickoff.cli.AddEntityCommand().parse(listOf("-n", "Product", "-d", tempDir.absolutePath))
            }

            // Duplicate entity with --force succeeds
            eu.andrer757.kickoff.cli.AddEntityCommand().parse(listOf("-n", "Product", "--force", "-d", tempDir.absolutePath))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `add entity rejects path traversal and non-identifier names`() {
        val parentDir = createTempDirectory("kickoff-traversal-parent").toFile()
        val projectDir = File(parentDir, "project")
        try {
            ProjectGenerator().generate(
                ProjectConfig("App", "com.test.secapp", projectDir.absolutePath, getTemplateDir().absolutePath, aiEnvironments = setOf("none"), gitInit = false)
            )
            assertFailsWith<Exception> {
                eu.andrer757.kickoff.cli.AddEntityCommand().parse(listOf("-n", "../Sibling", "-d", projectDir.absolutePath))
            }
            assertFalse(File(parentDir, "Sibling.kt").exists())
        } finally {
            parentDir.deleteRecursively()
        }
    }

    @Test
    fun `doctor enforces JDK 21 to 23 range`() {
        val jdk21 = eu.andrer757.kickoff.cli.DoctorService.diagnose(null) { "21.0.5" }.items.first { it.name == "Java JDK" }
        val jdk24 = eu.andrer757.kickoff.cli.DoctorService.diagnose(null) { "24.0.1" }.items.first { it.name == "Java JDK" }
        val jdk17 = eu.andrer757.kickoff.cli.DoctorService.diagnose(null) { "17.0.10" }.items.first { it.name == "Java JDK" }

        assertTrue(jdk21.passed)
        assertFalse(jdk24.passed)
        assertFalse(jdk17.passed)
    }

    @Test
    fun `add entity bumps Room version, is force-idempotent, validates types, and supports no-migration`() {
        val tempDir = createTempDirectory("kickoff-entity-migration").toFile()
        try {
            ProjectGenerator().generate(
                ProjectConfig("App", "com.test.migapp", tempDir.absolutePath, getTemplateDir().absolutePath, aiEnvironments = setOf("none"), gitInit = false)
            )
            val appDb = File(tempDir, "core/database/src/main/kotlin/com/test/migapp/core/database/AppDatabase.kt")

            // Unsupported field type fails
            assertFailsWith<Exception> {
                eu.andrer757.kickoff.cli.AddEntityCommand().parse(listOf("-n", "Blob", "-f", "id:String,raw:ByteArray", "-d", tempDir.absolutePath))
            }

            // Default bumps version 1 -> 2 and adds MIGRATION_1_2
            eu.andrer757.kickoff.cli.AddEntityCommand().parse(listOf("-n", "AuditNote", "-f", "id:String,count:Int,note:String?", "-d", tempDir.absolutePath))
            val afterFirst = appDb.readText()
            assertTrue(afterFirst.contains("version = 2"))
            assertTrue(afterFirst.contains("val MIGRATION_1_2 = object : Migration(1, 2)"))
            assertTrue(afterFirst.contains("`id` TEXT NOT NULL PRIMARY KEY, `count` INTEGER NOT NULL, `note` TEXT"))
            assertTrue(afterFirst.contains(".addMigrations(MIGRATION_1_2)"))

            // --force on existing entity stays at version = 2
            eu.andrer757.kickoff.cli.AddEntityCommand().parse(listOf("-n", "AuditNote", "--force", "-d", tempDir.absolutePath))
            assertTrue(appDb.readText().contains("version = 2"))

            // --no-migration adds entity without bumping version 2 -> 3
            eu.andrer757.kickoff.cli.AddEntityCommand().parse(listOf("-n", "DraftItem", "--no-migration", "-d", tempDir.absolutePath))
            val afterNoMig = appDb.readText()
            assertTrue(afterNoMig.contains("DraftItemEntity::class"))
            assertTrue(afterNoMig.contains("version = 2"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `add entity rejects invalid, keyword, duplicate, and empty field names`() {
        val tempDir = createTempDirectory("kickoff-entity-fields").toFile()
        try {
            ProjectGenerator().generate(
                ProjectConfig("App", "com.test.fieldapp", tempDir.absolutePath, getTemplateDir().absolutePath, aiEnvironments = setOf("none"), gitInit = false)
            )
            listOf(
                "id:String,class:String",
                "id:String,bad name:String",
                "id:String,foo`bar:String",
                "id:String,id:Int",
                "   "
            ).forEach { badFields ->
                assertFailsWith<Exception>("Expected failure for fields='$badFields'") {
                    eu.andrer757.kickoff.cli.AddEntityCommand().parse(listOf("-n", "Sample", "-f", badFields, "-d", tempDir.absolutePath))
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `add feature and module reject names collapsing to reserved keywords and preserve ktlint import order`() {
        val tempDir = createTempDirectory("kickoff-keyword-seg").toFile()
        try {
            ProjectGenerator().generate(
                ProjectConfig("App", "com.test.segapp", tempDir.absolutePath, getTemplateDir().absolutePath, aiEnvironments = setOf("none"), gitInit = false)
            )

            assertFailsWith<Exception> {
                eu.andrer757.kickoff.cli.AddFeatureCommand().parse(listOf("-n", "c-lass", "-d", tempDir.absolutePath))
            }
            assertFailsWith<Exception> {
                eu.andrer757.kickoff.cli.AddModuleCommand().parse(listOf("-n", "o-bject", "-d", tempDir.absolutePath))
            }

            // Inject a java.* import into MainActivity and confirm add feature keeps ktlint order
            val mainActivity = File(tempDir, "app/src/main/kotlin/com/test/segapp/MainActivity.kt")
            mainActivity.writeText(
                mainActivity.readText().replace(
                    "import dagger.hilt.android.AndroidEntryPoint",
                    "import dagger.hilt.android.AndroidEntryPoint\nimport java.util.UUID"
                )
            )
            eu.andrer757.kickoff.cli.AddFeatureCommand().parse(listOf("-n", "zeta", "-d", tempDir.absolutePath))
            val updated = mainActivity.readText()
            assertTrue(
                updated.indexOf("import com.test.segapp.feature.zeta.ZetaRoute") < updated.indexOf("import java.util.UUID"),
                "User package imports must appear before java.* imports for Ktlint compliance"
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `arch check ignores commented dependencies and catches com google android in core model`() {
        val tempDir = createTempDirectory("kickoff-arch-comments").toFile()
        try {
            ProjectGenerator().generate(
                ProjectConfig("App", "com.test.archcmt", tempDir.absolutePath, getTemplateDir().absolutePath, aiEnvironments = setOf("none"), gitInit = false)
            )

            val homeBuild = File(tempDir, "feature/home/build.gradle.kts")
            homeBuild.appendText("\n// implementation(project(\":feature:other\"))\n/* implementation(project(\":core:database\")) */\n")
            assertEquals("success", ArchChecker.check(tempDir).status)

            val modelBuild = File(tempDir, "core/model/build.gradle.kts")
            modelBuild.appendText("\ndependencies { implementation(\"com.google.android.material:material:1.12.0\") }\n")
            val result = ArchChecker.check(tempDir)
            assertEquals("failure", result.status)
            assertTrue(result.violations.any { it.module == ":core:model" })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `doctor checks Android API 37 platform`() {
        val report = DoctorService.diagnose(null) { "21.0.5" }
        assertTrue(report.items.any { it.name == "Android API 37 Platform" })
    }

    @Test
    fun `project inspector maps app and sdk projects accurately`() {
        val appDir = createTempDirectory("kickoff-inspect-app").toFile()
        val sdkDir = createTempDirectory("kickoff-inspect-sdk").toFile()
        try {
            ProjectGenerator().generate(
                ProjectConfig("Inspect App", "com.test.inspectapp", appDir.absolutePath, getTemplateDir().absolutePath, aiEnvironments = setOf("none"), gitInit = false)
            )
            eu.andrer757.kickoff.cli.AddFeatureCommand().parse(listOf("-n", "settings", "-d", appDir.absolutePath))
            eu.andrer757.kickoff.cli.AddEntityCommand().parse(listOf("-n", "Note", "-f", "id:String,title:String", "-d", appDir.absolutePath))

            val appMap = ProjectInspector.inspect(appDir)
            assertEquals("success", appMap.status)
            assertEquals("Inspect App", appMap.projectName)
            assertEquals("app", appMap.projectType)
            assertEquals("com.test.inspectapp", appMap.packageName)
            assertEquals(2, appMap.databaseVersion)
            assertTrue(appMap.modules.any { it.path == ":feature:settings" })
            assertTrue(appMap.routes.contains("HomeRoute"))
            assertTrue(appMap.routes.contains("SettingsRoute"))
            assertTrue(appMap.catalogLibraries.contains("androidx-compose-material3"))

            val userEntity = appMap.entities.firstOrNull { it.name == "User" }
            assertNotNull(userEntity)
            assertTrue(userEntity.hasDao)
            assertTrue(userEntity.hasRepository)
            assertTrue(userEntity.hasFake)

            val noteEntity = appMap.entities.firstOrNull { it.name == "Note" }
            assertNotNull(noteEntity)
            assertTrue(noteEntity.hasDao)
            assertTrue(noteEntity.hasRepository)
            assertFalse(noteEntity.hasFake)
            assertEquals(listOf("id:String", "title:String"), noteEntity.fields)

            ProjectGenerator().generate(
                ProjectConfig("Inspect SDK", "com.test.inspectsdk", sdkDir.absolutePath, getSdkTemplateDir().absolutePath, projectType = "sdk", aiEnvironments = setOf("none"), gitInit = false)
            )
            val sdkMap = ProjectInspector.inspect(sdkDir)
            assertEquals("success", sdkMap.status)
            assertEquals("sdk", sdkMap.projectType)
            assertEquals("com.test.inspectsdk", sdkMap.packageName)
            assertTrue(sdkMap.modules.any { it.path == ":sdk-core" })
            assertTrue(sdkMap.entities.isEmpty())
            assertTrue(sdkMap.routes.isEmpty())
        } finally {
            appDir.deleteRecursively()
            sdkDir.deleteRecursively()
        }
    }

    @Test
    fun `project verifier parses gradle diagnostics and supports arch mode and fake runner`() {
        val sampleOutput = """
            > Task :feature:home:compileDebugKotlin FAILED
            e: file:///tmp/app/feature/home/HomeScreen.kt:42:13 Unresolved reference: foo
            e: /tmp/app/feature/home/Other.kt: (10, 5): Type mismatch

            > Task :feature:home:detekt FAILED
            /tmp/app/feature/home/HomeScreen.kt:15:1: Function too long [LongMethod]

            > Task :feature:home:lintDebug FAILED
            /tmp/app/app/src/main/AndroidManifest.xml:9: Error: Exported receiver requires permission [ExportedReceiver]

            > Task :feature:home:testDebugUnitTest FAILED
            HomeViewModelTest > loads users FAILED
                org.opentest4j.AssertionFailedError: expected: <1> but was: <0>

            > Task :feature:home:spotlessKotlinCheck FAILED
            The following files had format violations:
                src/main/kotlin/HomeScreen.kt
            Run './gradlew spotlessApply' to fix these violations.
        """.trimIndent()

        val (failedTasks, diagnostics) = ProjectVerifier.parseGradleOutput(
            output = sampleOutput,
            projectRoot = File("/tmp/app"),
            includeFallback = true,
        )
        assertTrue(":feature:home:compileDebugKotlin" in failedTasks)
        assertTrue(":feature:home:detekt" in failedTasks)
        assertTrue(":feature:home:spotlessKotlinCheck" in failedTasks)
        assertTrue(diagnostics.any { it.tool == "kotlinc" && it.line == 42 })
        assertTrue(diagnostics.any { it.tool == "kotlinc" && it.line == 10 })
        assertTrue(diagnostics.any { it.tool == "detekt" && it.line == 15 })
        assertTrue(diagnostics.any { it.tool == "lint" && it.line == 9 })
        assertTrue(diagnostics.any { it.tool == "junit" && it.message.contains("loads users") })
        assertTrue(diagnostics.any { it.tool == "spotless" && it.file == "src/main/kotlin/HomeScreen.kt" })

        val fallbackOutput = """
            * What went wrong:
            Execution failed for task ':app:compileDebugKotlin'.
            > Could not resolve dependency com.example:missing:1.0.0.
            * Try:
            > Run with --stacktrace option.
        """.trimIndent()
        val (_, fallbackDiags) = ProjectVerifier.parseGradleOutput(fallbackOutput, includeFallback = true)
        assertTrue(fallbackDiags.any { it.tool == "gradle" && it.message.contains("missing:1.0.0") })

        val tempDir = createTempDirectory("kickoff-verify-cmd").toFile()
        try {
            ProjectGenerator().generate(
                ProjectConfig("Verify App", "com.test.verifyapp", tempDir.absolutePath, getTemplateDir().absolutePath, aiEnvironments = setOf("none"), gitInit = false)
            )
            val archOnly = ProjectVerifier.verify(tempDir, mode = "arch")
            assertEquals("success", archOnly.status)
            assertEquals(0, archOnly.exitCode)
            assertTrue(archOnly.archCheckPassed)

            var capturedCmd: List<String> = emptyList()
            val quickFail = ProjectVerifier.verify(
                projectRoot = tempDir,
                module = ":feature:home",
                mode = "quick",
                runner = { _, cmd ->
                    capturedCmd = cmd
                    ProjectVerifier.CommandOutput(1, sampleOutput)
                }
            )
            assertEquals("failure", quickFail.status)
            assertTrue(":feature:home:testDebugUnitTest" in capturedCmd)
            assertTrue(":feature:home:detekt" in capturedCmd)
            assertTrue(":feature:home:spotlessCheck" in capturedCmd)
            assertTrue("--continue" in capturedCmd)
            assertTrue(quickFail.diagnostics.isNotEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
