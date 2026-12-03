package dev.classgraph.vcs

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.classgraph.analysis.NodeAnalyzer
import dev.classgraph.model.ChangeStatus
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory

class ChangedDeclarationsTest : BasePlatformTestCase() {

    private fun changes(before: String?, after: String?): Map<String, ChangeStatus> {
        val factory = KtPsiFactory(project)
        val beforeFile = before?.let { factory.createFile("Plan.kt", it) }
        val afterFile: KtFile? = after?.let { myFixture.addFileToProject("app/Plan.kt", it) as KtFile }
        val analyzer = NodeAnalyzer(project)
        return ChangedDeclarations.compare(beforeFile, afterFile) { declaration, _ -> analyzer.nodeId(declaration, "/src/app/Plan.kt") }
            .associate { it.id.value.substringBefore('(').substringAfterLast('.') to it.status }
    }

    private val original = """
        package app

        class Plan(val id: String) {
            fun title(): String = "plan"

            class Step(val name: String)

            companion object {
                const val MAX = 3
            }
        }

        class Clock {
            fun now(): Long = 0
        }

        fun formatPlan(plan: Plan): String = plan.id
    """.trimIndent() + "\n"

    fun `test unchanged file touches nothing`() {
        assertEquals(emptyMap<String, ChangeStatus>(), changes(original, original))
    }

    fun `test a body change marks only the innermost declaration`() {
        val after = original.replace("Step(val name: String)", "Step(val name: String, val done: Boolean)")
        assertEquals(mapOf("Step" to ChangeStatus.MODIFIED), changes(original, after))
    }

    fun `test a companion object change marks its class`() {
        val after = original.replace("MAX = 3", "MAX = 4")
        assertEquals(mapOf("Plan" to ChangeStatus.MODIFIED), changes(original, after))
    }

    fun `test removed lines mark the declaration they were in`() {
        val after = original.replace("    fun now(): Long = 0\n", "")
        assertEquals(mapOf("Clock" to ChangeStatus.MODIFIED), changes(original, after))
    }

    fun `test added and deleted declarations`() {
        val after = original.replace("class Clock {", "class Timer {") + "\nclass Agenda\n"
        assertEquals(
            mapOf("Timer" to ChangeStatus.ADDED, "Agenda" to ChangeStatus.ADDED, "Clock" to ChangeStatus.DELETED),
            changes(original, after),
        )
    }

    fun `test top-level function change`() {
        val after = original.replace("= plan.id", "= plan.id.uppercase()")
        assertEquals(mapOf("formatPlan" to ChangeStatus.MODIFIED), changes(original, after))
    }

    fun `test new file adds everything and a deleted file deletes everything`() {
        val all = listOf("Plan", "Step", "Clock", "formatPlan")
        assertEquals(all.associateWith { ChangeStatus.ADDED }, changes(null, original))
        assertEquals(all.associateWith { ChangeStatus.DELETED }, changes(original, null))
    }
}
