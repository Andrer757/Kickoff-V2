package eu.andrer757.kickoff

import eu.andrer757.kickoff.generator.ProjectGenerator
import eu.andrer757.kickoff.model.ProjectConfig
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ProjectGeneratorTest {

    private fun getTemplateDir(): File {
        return File("../templates/now-in-android").let {
            if (it.exists()) it else File("templates/now-in-android")
        }
    }

    @Test
    fun `generator creates project structure and substitutes tokens`() {
        val tempDir = createTempDirectory("kickoff-test").toFile()
        try {
            val templateDir = getTemplateDir()

            val config = ProjectConfig(
                projectName = "Test Demo App",
                packageName = "com.test.demo",
                outputDir = tempDir.absolutePath,
                templateDir = templateDir.absolutePath,
                minSdk = 28,
                targetSdk = 35,
                aiEnvironments = setOf("all")
            )

            val result = ProjectGenerator().generate(config)

            assertEquals("success", result.status)
            assertEquals("Test Demo App", result.projectName)
            assertEquals("com.test.demo", result.packageName)
            assertTrue(result.modules.contains(":app"))
            assertTrue(result.modules.contains(":core:common"))
            assertTrue(result.modules.contains(":core:connectivity"))
            assertTrue(result.modules.contains(":core:data"))
            assertTrue(result.modules.contains(":core:testing"))
            assertTrue(result.modules.contains(":feature:home"))

            // Check settings.gradle.kts
            val settingsFile = File(tempDir, "settings.gradle.kts")
            assertTrue(settingsFile.exists())
            assertTrue(settingsFile.readText().contains("rootProject.name = \"Test Demo App\""))

            // Check package mapping
            val mainActivity = File(tempDir, "app/src/main/kotlin/com/test/demo/MainActivity.kt")
            assertTrue(mainActivity.exists(), "MainActivity should exist at mapped package directory")
            val mainActivityContent = mainActivity.readText()
            assertTrue(mainActivityContent.contains("package com.test.demo"))
            assertTrue(mainActivityContent.contains("import com.test.demo.core.designsystem.AppTheme"))
            assertTrue(mainActivityContent.contains("rememberSaveableStateHolderNavEntryDecorator()"))
            assertTrue(mainActivityContent.contains("rememberViewModelStoreNavEntryDecorator()"))

            // Check minSdk & targetSdk substituted in convention plugin
            val appConvention = File(tempDir, "build-logic/convention/src/main/kotlin/AndroidApplicationConventionPlugin.kt")
            assertTrue(appConvention.exists())
            val appConventionContent = appConvention.readText()
            assertTrue(appConventionContent.contains("minSdk = 28"))
            assertTrue(appConventionContent.contains("targetSdk = 35"))

            // Check the Gradle daemon is pinned to JDK 21
            val daemonJvm = File(tempDir, "gradle/gradle-daemon-jvm.properties")
            assertTrue(daemonJvm.exists(), "gradle-daemon-jvm.properties should be copied")
            assertTrue("toolchainVersion=21" in daemonJvm.readLines())

            // Check .gitignore exists in target
            val gitignore = File(tempDir, ".gitignore")
            assertTrue(gitignore.exists(), ".gitignore should exist in generated project")
            val gitignoreLines = gitignore.readLines()
            assertTrue("**/build/" in gitignoreLines, "module build directories should be ignored")
            assertTrue(".kotlin/" in gitignoreLines, "Kotlin 2 .kotlin/ directory should be ignored")
            assertFalse("schemas/" in gitignoreLines, "Room schemas must stay tracked")

            // Check AI directories exist for 'all'
            assertTrue(File(tempDir, ".claude/agents").exists())
            assertTrue(File(tempDir, ".github/agents").exists())
            assertTrue(File(tempDir, ".cursor/rules").exists())
            assertTrue(File(tempDir, ".agents/agents").exists())
            assertTrue(File(tempDir, "scripts/setup-ai.sh").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `embedded quality-verifier has no publishing setup`() {
        val tempDir = createTempDirectory("kickoff-test-qv").toFile()
        try {
            val config = ProjectConfig(
                projectName = "QV App",
                packageName = "com.test.qv",
                outputDir = tempDir.absolutePath,
                templateDir = getTemplateDir().absolutePath,
                aiEnvironments = setOf("none")
            )

            val result = ProjectGenerator().generate(config)
            assertEquals("success", result.status)

            val buildScript = File(tempDir, "build-logic/quality-verifier/build.gradle.kts")
            assertTrue(buildScript.exists(), "quality-verifier should be embedded")
            val content = buildScript.readText()
            listOf("com.gradleup.nmcp", "maven-publish", "signing", "publishing", "withJavadocJar").forEach {
                assertFalse(content.contains(it), "Embedded quality-verifier must not contain '$it':\n$content")
            }
            assertTrue(content.contains("`kotlin-dsl`"))
            assertTrue(content.contains("id = \"eu.andrer757.quality-verifier\""))
            assertTrue(content.contains("detekt-gradle-plugin"))
            assertTrue(File(tempDir, "build-logic/quality-verifier/src/main").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `generator escapes special characters in project name`() {
        val tempDir = createTempDirectory("kickoff-test-escape").toFile()
        try {
            val templateDir = getTemplateDir()

            val config = ProjectConfig(
                projectName = "Foo \"Bar\" & <Baz> \$Qux",
                packageName = "com.test.escape",
                outputDir = tempDir.absolutePath,
                templateDir = templateDir.absolutePath
            )

            val result = ProjectGenerator().generate(config)
            assertEquals("success", result.status)

            val settingsFile = File(tempDir, "settings.gradle.kts")
            assertTrue(settingsFile.exists())
            val settingsContent = settingsFile.readText()
            assertTrue(settingsContent.contains("rootProject.name = \"Foo \\\"Bar\\\" & <Baz> \\\$Qux\""))

            val manifestFile = File(tempDir, "app/src/main/AndroidManifest.xml")
            assertTrue(manifestFile.exists())
            val manifestContent = manifestFile.readText()
            assertTrue(manifestContent.contains("&amp;"))
            assertTrue(manifestContent.contains("&lt;Baz&gt;"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `generator rejects invalid package names`() {
        val tempDir = createTempDirectory("kickoff-test-invalid-pkg").toFile()
        try {
            val templateDir = getTemplateDir()
            val generator = ProjectGenerator()

            // Keyword in package
            val res1 = generator.generate(ProjectConfig("App", "com.fun.app", tempDir.absolutePath, templateDir.absolutePath))
            assertEquals("error", res1.status)
            assertTrue(res1.message!!.contains("reserved keyword"))

            // Single segment
            val res2 = generator.generate(ProjectConfig("App", "myapp", tempDir.absolutePath, templateDir.absolutePath))
            assertEquals("error", res2.status)
            assertTrue(res2.message!!.contains("at least two segments"))

            // Invalid characters
            val res3 = generator.generate(ProjectConfig("App", "com.my-app.test", tempDir.absolutePath, templateDir.absolutePath))
            assertEquals("error", res3.status)
            assertTrue(res3.message!!.contains("not a valid Java/Kotlin identifier"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `generator rejects invalid SDK configurations and names`() {
        val tempDir = createTempDirectory("kickoff-test-invalid-sdk").toFile()
        try {
            val templateDir = getTemplateDir()
            val generator = ProjectGenerator()

            // Blank name
            val res1 = generator.generate(ProjectConfig("  ", "com.test.app", tempDir.absolutePath, templateDir.absolutePath))
            assertEquals("error", res1.status)
            assertTrue(res1.message!!.contains("cannot be blank"))

            // minSdk <= 0
            val res2 = generator.generate(ProjectConfig("App", "com.test.app", tempDir.absolutePath, templateDir.absolutePath, minSdk = 0))
            assertEquals("error", res2.status)
            assertTrue(res2.message!!.contains("greater than 0"))

            // targetSdk < minSdk
            val res3 = generator.generate(ProjectConfig("App", "com.test.app", tempDir.absolutePath, templateDir.absolutePath, minSdk = 30, targetSdk = 28))
            assertEquals("error", res3.status)
            assertTrue(res3.message!!.contains("cannot be less than minSdk"))

            // invalid AI option
            val res4 = generator.generate(ProjectConfig("App", "com.test.app", tempDir.absolutePath, templateDir.absolutePath, aiEnvironments = setOf("invalid_ai")))
            assertEquals("error", res4.status)
            assertTrue(res4.message!!.contains("Invalid AI environment"))

            // targetSdk > compileSdk (37)
            val res5 = generator.generate(ProjectConfig("App", "com.test.app", tempDir.absolutePath, templateDir.absolutePath, targetSdk = 38))
            assertEquals("error", res5.status)
            assertTrue(res5.message!!.contains("37"))

            // none combined with other AI environments
            val res6 = generator.generate(ProjectConfig("App", "com.test.app", tempDir.absolutePath, templateDir.absolutePath, aiEnvironments = setOf("claude", "none")))
            assertEquals("error", res6.status)
            assertTrue(res6.message!!.contains("cannot be combined"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `generator defaults targetSdk to 37 and embeds quality-verifier for custom template path`() {
        val customTemplateParent = createTempDirectory("kickoff-custom-tpl").toFile()
        val targetDir = createTempDirectory("kickoff-target-37").toFile()
        try {
            val copiedTemplate = File(customTemplateParent, "my-app-template")
            getTemplateDir().copyRecursively(copiedTemplate, overwrite = true)

            val config = ProjectConfig(
                projectName = "Api37 App",
                packageName = "com.test.api37",
                outputDir = targetDir.absolutePath,
                templateDir = copiedTemplate.absolutePath,
                aiEnvironments = setOf("none"),
                gitInit = false
            )
            assertEquals(37, config.targetSdk)

            val result = ProjectGenerator().generate(config)
            assertEquals("success", result.status)

            val appConvention = File(targetDir, "build-logic/convention/src/main/kotlin/AndroidApplicationConventionPlugin.kt").readText()
            assertTrue(appConvention.contains("targetSdk = 37"))
            assertTrue(File(targetDir, "build-logic/quality-verifier/build.gradle.kts").exists())
        } finally {
            customTemplateParent.deleteRecursively()
            targetDir.deleteRecursively()
        }
    }

    @Test
    fun `generator with ai none excludes all ai directories and scripts`() {
        val tempDir = createTempDirectory("kickoff-test-none").toFile()
        try {
            val templateDir = getTemplateDir()

            val config = ProjectConfig(
                projectName = "Clean App",
                packageName = "com.test.clean",
                outputDir = tempDir.absolutePath,
                templateDir = templateDir.absolutePath,
                aiEnvironments = setOf("none")
            )

            val result = ProjectGenerator().generate(config)
            assertEquals("success", result.status)

            // Main app files exist
            assertTrue(File(tempDir, "app/src/main/kotlin/com/test/clean/MainActivity.kt").exists())
            assertTrue(File(tempDir, "gradlew").exists())

            // AI directories must NOT exist
            assertFalse(File(tempDir, ".claude").exists())
            assertFalse(File(tempDir, ".github/agents").exists())
            assertFalse(File(tempDir, ".cursor").exists())
            assertFalse(File(tempDir, ".agents").exists())
            assertFalse(File(tempDir, "scripts/setup-ai.sh").exists())
            assertFalse(File(tempDir, "scripts/setup-ai.ps1").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `generator with ai claude includes only claude`() {
        val tempDir = createTempDirectory("kickoff-test-claude").toFile()
        try {
            val templateDir = getTemplateDir()

            val config = ProjectConfig(
                projectName = "Claude App",
                packageName = "com.test.claude",
                outputDir = tempDir.absolutePath,
                templateDir = templateDir.absolutePath,
                aiEnvironments = setOf("claude")
            )

            val result = ProjectGenerator().generate(config)
            assertEquals("success", result.status)

            assertTrue(File(tempDir, ".claude/agents").exists())
            assertTrue(File(tempDir, "scripts/setup-ai.sh").exists())

            assertFalse(File(tempDir, ".github/agents").exists())
            assertFalse(File(tempDir, ".cursor").exists())
            assertFalse(File(tempDir, ".agents").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `generator with ai cursor includes cursor and agents skills`() {
        val tempDir = createTempDirectory("kickoff-test-cursor").toFile()
        try {
            val templateDir = getTemplateDir()

            val config = ProjectConfig(
                projectName = "Cursor App",
                packageName = "com.test.cursor",
                outputDir = tempDir.absolutePath,
                templateDir = templateDir.absolutePath,
                aiEnvironments = setOf("cursor")
            )

            val result = ProjectGenerator().generate(config)
            assertEquals("success", result.status)

            assertTrue(File(tempDir, ".cursor/rules").exists())
            assertTrue(File(tempDir, ".agents/skills").exists())
            assertTrue(File(tempDir, "scripts/setup-ai.sh").exists())

            assertFalse(File(tempDir, ".claude").exists())
            assertFalse(File(tempDir, ".github/agents").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `generator creates sdk project with bcv dumps and sample app`() {
        val tempDir = createTempDirectory("kickoff-test-sdk").toFile()
        try {
            val sdkTemplateDir = File("../templates/android-sdk").let {
                if (it.exists()) it else File("templates/android-sdk")
            }

            val config = ProjectConfig(
                projectName = "Pay SDK",
                packageName = "com.test.paysdk",
                outputDir = tempDir.absolutePath,
                templateDir = sdkTemplateDir.absolutePath,
                projectType = "sdk",
                gitInit = true
            )

            val result = ProjectGenerator().generate(config)
            assertEquals("success", result.status)
            assertEquals("Pay SDK", result.projectName)
            assertEquals("sdk", result.projectType)

            assertTrue(result.modules.contains(":sdk-core"))
            assertTrue(result.modules.contains(":sdk-ui"))
            assertTrue(result.modules.contains(":sdk-testing"))
            assertTrue(result.modules.contains(":sample"))

            // Verify BCV dump has substituted package with slashes
            val bcvFile = File(tempDir, "sdk-core/api/sdk-core.api")
            assertTrue(bcvFile.exists(), "BCV api file should exist")
            val bcvContent = bcvFile.readText()
            assertTrue(bcvContent.contains("com/test/paysdk/sdk/core/SdkClient"))
            assertTrue(bcvContent.contains("public abstract interface annotation class com/test/paysdk/sdk/core/InternalSdkApi"))
            assertTrue(bcvContent.contains("public abstract fun initialize-IoAF18A (Lkotlin/coroutines/Continuation;)Ljava/lang/Object;"))
            assertTrue(bcvContent.endsWith("}\n\n"), "BCV dumps end with a blank line")

            val sdkClientSource = File(tempDir, "sdk-core/src/main/kotlin/com/test/paysdk/sdk/core/SdkClient.kt").readText()
            assertTrue(sdkClientSource.contains("@OptIn(InternalSdkApi::class)"))

            // Verify entry points
            assertEquals("sdk-core/src/main/kotlin/com/test/paysdk/sdk/core/SdkClient.kt", result.entryPoints["sdkClient"])
            assertEquals("sample/src/main/kotlin/com/test/paysdk/sample/SampleMainActivity.kt", result.entryPoints["sampleActivity"])

            // Verify the Gradle daemon is pinned to JDK 21
            val daemonJvm = File(tempDir, "gradle/gradle-daemon-jvm.properties")
            assertTrue(daemonJvm.exists(), "gradle-daemon-jvm.properties should be copied")
            assertTrue("toolchainVersion=21" in daemonJvm.readLines())

            // Verify git repo was initialized
            assertTrue(File(tempDir, ".git").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `generator defaults to lean generic ai kit and rejects invalid aiKit`() {
        val tempDir = createTempDirectory("kickoff-test-lean-default").toFile()
        try {
            val defaultConfig = ProjectConfig(
                projectName = "Lean Default App",
                packageName = "com.test.leandefault",
                outputDir = tempDir.absolutePath,
                templateDir = getTemplateDir().absolutePath,
                gitInit = false,
            )
            assertEquals(setOf("generic"), defaultConfig.aiEnvironments)
            assertEquals("lean", defaultConfig.aiKit)

            val result = ProjectGenerator().generate(defaultConfig)
            assertEquals("success", result.status)
            assertEquals("lean", result.aiKit)
            assertEquals(listOf("generic"), result.aiEnvironments)

            assertTrue(File(tempDir, "AGENTS.md").exists())
            assertTrue(File(tempDir, ".agents/agents").exists())
            assertFalse(File(tempDir, ".claude").exists())
            assertFalse(File(tempDir, ".github/agents").exists())
            assertFalse(File(tempDir, ".github/governance").exists())
            assertFalse(File(tempDir, ".cursor").exists())

            val badKit = ProjectGenerator().generate(
                defaultConfig.copy(aiKit = "enterprise", outputDir = File(tempDir, "sub").absolutePath)
            )
            assertEquals("error", badKit.status)
            assertTrue(badKit.message!!.contains("Invalid AI kit"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
