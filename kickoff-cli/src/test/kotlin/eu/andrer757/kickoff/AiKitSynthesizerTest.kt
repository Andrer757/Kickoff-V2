package eu.andrer757.kickoff

import eu.andrer757.kickoff.generator.AiKitSynthesizer
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AiKitSynthesizerTest {

    private fun getCanonicalAgentsDir(): File {
        return File("../templates/now-in-android/.agents").let {
            if (it.exists()) it else File("templates/now-in-android/.agents")
        }
    }

    private fun frontmatterOf(file: File): List<String> {
        val lines = file.readLines()
        assertEquals("---", lines.first(), "${file.name} should start with frontmatter")
        val end = lines.drop(1).indexOf("---")
        assertTrue(end >= 0, "${file.name} should close its frontmatter")
        return lines.subList(1, end + 1)
    }

    private fun descriptionOf(file: File): String {
        val line = frontmatterOf(file).single { it.startsWith("description:") }
        return line.removePrefix("description:").trim().removeSurrounding("\"")
    }

    private fun withCanonicalAgent(agentMarkdown: String, block: (File) -> Unit) {
        val canonicalDir = createTempDirectory("kickoff-canonical").toFile()
        val targetDir = createTempDirectory("kickoff-target").toFile()
        try {
            File(canonicalDir, "agents").mkdirs()
            File(canonicalDir, "agents/TestAgent.md").writeText(agentMarkdown.trimIndent())
            AiKitSynthesizer().synthesize(canonicalDir, targetDir, setOf("claude"))
            block(File(targetDir, ".claude/agents/TestAgent.md"))
        } finally {
            canonicalDir.deleteRecursively()
            targetDir.deleteRecursively()
        }
    }

    @Test
    fun `every template agent gets a real description for every ai target`() {
        val targetDir = createTempDirectory("kickoff-aikit-all").toFile()
        try {
            val canonicalDir = getCanonicalAgentsDir()
            val agentNames = File(canonicalDir, "agents").listFiles { f -> f.extension == "md" }!!
                .map { it.nameWithoutExtension }
            assertTrue(agentNames.isNotEmpty())

            AiKitSynthesizer().synthesize(canonicalDir, targetDir, setOf("all"), aiKit = "full")

            val outputs = agentNames.flatMap { name ->
                listOf(
                    File(targetDir, ".claude/agents/$name.md"),
                    File(targetDir, ".github/agents/$name.agent.md"),
                    File(targetDir, ".cursor/rules/${name.lowercase()}.mdc")
                )
            }
            outputs.forEach { file ->
                assertTrue(file.exists(), "${file.path} should be generated")
                val description = descriptionOf(file)
                assertFalse(description in setOf(">", "|", ">-", "|-", ""), "${file.name} has a placeholder description: $description")
                assertTrue(description.length > 40, "${file.name} description looks truncated: $description")
            }
        } finally {
            targetDir.deleteRecursively()
        }
    }

    @Test
    fun `claude agents have no tools allowlist by default and no settings file`() {
        val targetDir = createTempDirectory("kickoff-aikit-claude").toFile()
        try {
            AiKitSynthesizer().synthesize(getCanonicalAgentsDir(), targetDir, setOf("claude"))

            val agents = File(targetDir, ".claude/agents").listFiles { f -> f.extension == "md" }!!
            assertTrue(agents.isNotEmpty())
            agents.forEach { file ->
                assertFalse(frontmatterOf(file).any { it.startsWith("tools:") }, "${file.name} should not restrict tools")
            }
            assertFalse(File(targetDir, ".claude/settings.json").exists())
        } finally {
            targetDir.deleteRecursively()
        }
    }

    @Test
    fun `claude agent passes through model and effort`() {
        withCanonicalAgent(
            """
            ---
            name: TestAgent
            description: Reviews code.
            model: sonnet
            effort: high
            ---

            Body.
            """
        ) { agent ->
            val frontmatter = frontmatterOf(agent)
            assertTrue("model: sonnet" in frontmatter)
            assertTrue("effort: high" in frontmatter)
            assertFalse(frontmatter.any { it.startsWith("tools:") })
        }
    }

    @Test
    fun `claude agent keeps an explicit canonical tools list`() {
        withCanonicalAgent(
            """
            ---
            name: TestAgent
            description: Reviews code.
            tools:
              - Read
              - Grep
              - mcp__engram__*
            ---

            Body.
            """
        ) { agent ->
            assertTrue("tools: Read, Grep, mcp__engram__*" in frontmatterOf(agent))
        }
    }

    @Test
    fun `folded and literal block scalars are parsed`() {
        withCanonicalAgent(
            """
            ---
            name: TestAgent
            description: >
              First line with a colon: kept,
              folded into one line.

              Second paragraph.
            skills:
              - some-skill
            ---

            Body.
            """
        ) { agent ->
            assertEquals("First line with a colon: kept, folded into one line.\\nSecond paragraph.", descriptionOf(agent))
            val frontmatter = frontmatterOf(agent)
            assertTrue("skills:" in frontmatter)
            assertTrue("  - some-skill" in frontmatter)
        }

        withCanonicalAgent(
            """
            ---
            name: TestAgent
            description: |
              Line one.
              Line "two".
            ---

            Body.
            """
        ) { agent ->
            assertEquals("Line one.\\nLine \\\"two\\\".", descriptionOf(agent))
        }
    }

    @Test
    fun `synthesizes abstract tiers for claude and codex merge-safe AGENTS md`() {
        val root = createTempDirectory("kickoff-codex-test").toFile()
        try {
            val canonical = File(root, "canonical/.agents").apply { mkdirs() }
            File(canonical, "agents").mkdirs()
            File(canonical, "skills/sample-skill").mkdirs()
            File(canonical, "skills/sample-skill/SKILL.md").writeText("---\nname: sample-skill\n---\n")
            File(canonical, "agents/LeadAgent.md").writeText("---\nname: LeadAgent\ntier: lead\ndescription: Lead\n---\n\nLead body.\n")

            val target = File(root, "target").apply { mkdirs() }
            val agentsMd = File(target, "AGENTS.md")
            agentsMd.writeText("# User Notes\n\nKeep me.\n")

            AiKitSynthesizer().synthesize(canonical, target, setOf("claude", "copilot", "codex"), aiKit = "full")

            val claudeLead = File(target, ".claude/agents/LeadAgent.md").readText()
            assertTrue(claudeLead.contains("model: opus"))
            assertTrue(claudeLead.contains("effort: high"))

            val copilotLead = File(target, ".github/agents/LeadAgent.agent.md").readText()
            assertTrue(copilotLead.contains("> Role Tier: lead"))

            val codexAgents = agentsMd.readText()
            assertTrue(codexAgents.contains("# User Notes"))
            assertTrue(codexAgents.contains("<!-- KICKOFF:BEGIN -->"))
            assertTrue(codexAgents.contains("| `LeadAgent` | `lead` | Lead |"))
            assertTrue(File(target, ".agents/skills/sample-skill/SKILL.md").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `lean kit generates compact AGENTS md, 6 app skills incl store-release-build, 2 agents, and excludes governance`() {
        val targetDir = createTempDirectory("kickoff-aikit-lean").toFile()
        try {
            AiKitSynthesizer().synthesize(
                canonicalAgentsDir = getCanonicalAgentsDir(),
                targetDir = targetDir,
                selectedAi = setOf("generic"),
                aiKit = "lean",
                projectType = "app",
            )

            val agents = File(targetDir, ".agents/agents").listFiles { f -> f.extension == "md" }!!
                .map { it.nameWithoutExtension }.toSet()
            assertEquals(setOf("AndroidProgrammer", "AndroidTestReviewer"), agents)

            val skills = File(targetDir, ".agents/skills").listFiles { f -> f.isDirectory }!!
                .map { it.name }.toSet()
            assertEquals(
                setOf(
                    "android-arch-conventions-skill",
                    "android-arch-layers-skill",
                    "android-arch-build-skill",
                    "android-compose-ui-skill",
                    "android-testing-strategies-skill",
                    "store-release-build",
                ),
                skills
            )

            val releaseSkill = File(targetDir, ".agents/skills/store-release-build/SKILL.md").readText()
            assertTrue(releaseSkill.contains("ANDROID_KEYSTORE_PASSWORD"))
            assertFalse(releaseSkill.contains("/home/"), "store-release-build must not contain hardcoded workstation paths")

            assertFalse(File(targetDir, ".github/governance").exists())
            assertFalse(File(targetDir, ".github/backlog").exists())
            assertFalse(File(targetDir, ".github/policies").exists())

            val agentsMd = File(targetDir, "AGENTS.md")
            assertTrue(agentsMd.exists(), "Lean kit should generate root AGENTS.md")
            val text = agentsMd.readText()
            assertTrue(text.contains("<!-- KICKOFF:BEGIN -->"))
            assertTrue(text.contains("kickoff inspect --json"))
            assertTrue(text.contains("kickoff verify"))
            assertTrue(text.contains("NavDisplay"))
            assertTrue(text.contains("store-release-build"))
            assertTrue(text.lines().size <= 60, "Lean AGENTS.md should stay compact, got ${text.lines().size} lines")
        } finally {
            targetDir.deleteRecursively()
        }
    }

    @Test
    fun `lean kit for sdk excludes store-release-build`() {
        val targetDir = createTempDirectory("kickoff-aikit-lean-sdk").toFile()
        try {
            AiKitSynthesizer().synthesize(
                canonicalAgentsDir = getCanonicalAgentsDir(),
                targetDir = targetDir,
                selectedAi = setOf("generic"),
                aiKit = "lean",
                projectType = "sdk",
            )

            val skills = File(targetDir, ".agents/skills").listFiles { f -> f.isDirectory }!!
                .map { it.name }.toSet()
            assertEquals(
                setOf(
                    "android-arch-conventions-skill",
                    "android-arch-layers-skill",
                    "android-arch-build-skill",
                    "android-compose-ui-skill",
                    "android-testing-strategies-skill",
                ),
                skills
            )
            assertFalse("store-release-build" in skills)
        } finally {
            targetDir.deleteRecursively()
        }
    }

    @Test
    fun `full kit preserves all 16 agents and governance directories`() {
        val targetDir = createTempDirectory("kickoff-aikit-full").toFile()
        try {
            AiKitSynthesizer().synthesize(
                canonicalAgentsDir = getCanonicalAgentsDir(),
                targetDir = targetDir,
                selectedAi = setOf("generic"),
                aiKit = "full",
            )

            val agents = File(targetDir, ".agents/agents").listFiles { f -> f.extension == "md" }!!
            assertEquals(16, agents.size)
            assertTrue(File(targetDir, ".github/governance").exists())
            assertTrue(File(targetDir, ".github/backlog").exists())
            assertTrue(File(targetDir, ".github/policies").exists())
        } finally {
            targetDir.deleteRecursively()
        }
    }
}
