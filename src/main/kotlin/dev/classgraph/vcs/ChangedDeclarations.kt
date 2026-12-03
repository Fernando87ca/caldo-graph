package dev.classgraph.vcs

import com.intellij.diff.comparison.ComparisonManager
import com.intellij.diff.comparison.ComparisonPolicy
import com.intellij.openapi.progress.DumbProgressIndicator
import com.intellij.psi.util.PsiTreeUtil
import dev.classgraph.model.ChangeStatus
import dev.classgraph.model.NodeId
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration

/** A graphable declaration touched by an uncommitted change; [name] and [packageName] let a deleted one still be drawn. */
data class ChangedDeclaration(val id: NodeId, val status: ChangeStatus, val name: String, val packageName: String)

/**
 * Finds the declarations (classes, objects and top-level functions) that a change of one Kotlin file touches,
 * comparing the file before and after line by line. A change is attributed to the innermost such declaration around it,
 * so editing a nested class does not mark its outer class, and companion objects count as part of their class.
 * Purely syntactic: works on PSI parsed from an old revision's text. Call inside a read action.
 */
object ChangedDeclarations {

    /**
     * [before] / [after] are the file in the last commit and now (null when it did not exist on that side);
     * [idOf] gives a declaration's node id, with the path the file had on that side.
     */
    fun compare(before: KtFile?, after: KtFile?, idOf: (KtDeclaration, side: Side) -> NodeId?): List<ChangedDeclaration> {
        val beforeIds = before?.let { ids(it) { d -> idOf(d, Side.BEFORE) } }.orEmpty()
        val afterIds = after?.let { ids(it) { d -> idOf(d, Side.AFTER) } }.orEmpty()

        val touchedBefore = LinkedHashSet<KtDeclaration>()
        val touchedAfter = LinkedHashSet<KtDeclaration>()
        if (before != null && after != null) {
            val beforeLines = LineIndex(before.text)
            val afterLines = LineIndex(after.text)
            val fragments = ComparisonManager.getInstance()
                .compareLines(before.text, after.text, ComparisonPolicy.DEFAULT, DumbProgressIndicator.INSTANCE)
            for (fragment in fragments) {
                touchedBefore += touched(before, beforeLines, fragment.startLine1, fragment.endLine1)
                touchedAfter += touched(after, afterLines, fragment.startLine2, fragment.endLine2)
            }
        }

        val result = LinkedHashMap<NodeId, ChangedDeclaration>()
        fun put(declaration: KtDeclaration, id: NodeId, status: ChangeStatus) {
            result.putIfAbsent(id, ChangedDeclaration(id, status, declaration.name.orEmpty(), declaration.containingKtFile.packageFqName.asString()))
        }
        // Order: what is in the file now first, in source order; then what disappeared.
        for ((declaration, id) in afterIds) {
            when {
                id !in beforeIds.values -> put(declaration, id, ChangeStatus.ADDED)
                declaration in touchedAfter -> put(declaration, id, ChangeStatus.MODIFIED)
            }
        }
        val afterIdSet = afterIds.values.toSet()
        for ((declaration, id) in beforeIds) {
            when {
                id !in afterIdSet -> put(declaration, id, ChangeStatus.DELETED)
                declaration in touchedBefore -> put(declaration, id, ChangeStatus.MODIFIED)
            }
        }
        return result.values.toList()
    }

    enum class Side { BEFORE, AFTER }

    /** Graphable declarations of [file] in source order, as in the graph: nested classes have their own boxes. */
    fun graphable(file: KtFile): List<KtDeclaration> =
        PsiTreeUtil.findChildrenOfAnyType(file, KtClassOrObject::class.java, KtNamedFunction::class.java)
            .filter(::isGraphable)

    private fun isGraphable(declaration: KtDeclaration): Boolean = when (declaration) {
        is KtEnumEntry -> false
        is KtObjectDeclaration -> !declaration.isCompanion() && !declaration.isObjectLiteral() && !declaration.isLocal
        is KtClassOrObject -> !declaration.isLocal
        is KtNamedFunction -> declaration.isTopLevel
        else -> false
    }

    private fun ids(file: KtFile, idOf: (KtDeclaration) -> NodeId?): Map<KtDeclaration, NodeId> =
        graphable(file).mapNotNull { d -> idOf(d)?.let { d to it } }.toMap(LinkedHashMap())

    /**
     * Declarations around lines [start, end) of [file]. An empty range (lines only removed on the other side) still
     * touches the declaration around the position where they were.
     */
    private fun touched(file: KtFile, lines: LineIndex, start: Int, end: Int): List<KtDeclaration> {
        val lineNumbers = if (end > start) start until end else listOf(start)
        return lineNumbers.mapNotNull { line ->
            val offset = lines.firstNonBlank(line) ?: return@mapNotNull null
            innermostGraphable(file, offset)
        }
    }

    private fun innermostGraphable(file: KtFile, offset: Int): KtDeclaration? {
        var element = file.findElementAt(offset)
        while (element != null && element !is KtFile) {
            if (element is KtDeclaration && isGraphable(element)) return element
            element = element.parent
        }
        return null
    }

    /** Line starts of a text split on '\n', the way the line comparison counts lines. */
    private class LineIndex(private val text: String) {
        private val starts: IntArray = buildList {
            add(0)
            text.forEachIndexed { i, c -> if (c == '\n') add(i + 1) }
        }.toIntArray()

        /** Offset of the first non-blank character of [line], or of the line start when it is blank; null past the end. */
        fun firstNonBlank(line: Int): Int? {
            if (text.isEmpty()) return null
            val start = starts.getOrNull(line.coerceAtMost(starts.size - 1)) ?: return null
            val end = starts.getOrNull(line + 1) ?: text.length
            val nonBlank = (start until end).firstOrNull { !text[it].isWhitespace() }
            return (nonBlank ?: start).coerceAtMost(text.length - 1)
        }
    }
}
