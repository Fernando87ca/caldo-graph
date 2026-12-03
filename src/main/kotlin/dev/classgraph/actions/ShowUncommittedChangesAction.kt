package dev.classgraph.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.vcs.VcsDataKeys
import dev.classgraph.toolwindow.ClassGraphService

/**
 * Opens the "Uncommitted Changes" diagram: the classes and functions touched by the changes selected in the Commit
 * view, or by all uncommitted changes (including files not yet added to VCS) when invoked anywhere else.
 */
class ShowUncommittedChangesAction : DumbAwareAction() {

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null
        if (e.isFromContextMenu && !e.getData(VcsDataKeys.CHANGES).isNullOrEmpty()) {
            e.presentation.text = "Show Selected Changes in Caldo Graph"
        }
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val selected = if (e.isFromContextMenu) e.getData(VcsDataKeys.CHANGES)?.toList()?.takeIf { it.isNotEmpty() } else null
        ClassGraphService.getInstance(project).showUncommittedChanges(selected)
    }
}
