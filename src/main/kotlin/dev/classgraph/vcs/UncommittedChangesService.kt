package dev.classgraph.vcs

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.ChangeListListener
import com.intellij.openapi.vcs.changes.ChangeListManager
import com.intellij.psi.PsiManager
import com.intellij.util.Alarm
import dev.classgraph.analysis.NodeAnalyzer
import dev.classgraph.model.ChangeStatus
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Which Kotlin declarations the project's uncommitted changes (including files not yet added to VCS) touch.
 * Keeps a snapshot of the change status of every touched declaration, recomputed in the background whenever the
 * VCS change list is updated, for diagrams to mark their boxes; and builds the list for the "uncommitted changes" diagram.
 */
@Service(Service.Level.PROJECT)
class UncommittedChangesService(private val project: Project) : Disposable {

    /** Node id → status, for every declaration touched by the uncommitted changes. */
    @Volatile
    var statuses: Map<String, ChangeStatus> = emptyMap()
        private set

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val alarm = Alarm(Alarm.ThreadToUse.POOLED_THREAD, this)

    init {
        project.messageBus.connect(this).subscribe(ChangeListListener.TOPIC, object : ChangeListListener {
            override fun changeListUpdateDone() = scheduleRefresh()
        })
        scheduleRefresh()
    }

    fun statusOf(id: String): ChangeStatus? = statuses[id]

    /** [listener] runs on the EDT whenever [statuses] change, until [parent] is disposed. */
    fun addListener(parent: Disposable, listener: () -> Unit) {
        listeners += listener
        Disposer.register(parent) { listeners -= listener }
    }

    /**
     * Computes in the background the declarations touched by [changes] (all uncommitted changes and unversioned files
     * when null) and hands them to [onEdt].
     */
    fun collect(changes: Collection<Change>?, onEdt: (List<ChangedDeclaration>) -> Unit) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = compute(changes)
            ApplicationManager.getApplication().invokeLater({ onEdt(result) }, ModalityState.any(), project.disposed)
        }
    }

    private fun scheduleRefresh() {
        if (project.isDisposed) return
        alarm.cancelAllRequests()
        alarm.addRequest(::refresh, REFRESH_DELAY_MS)
    }

    private fun refresh() {
        val fresh = compute(null).associate { it.id.value to it.status }
        if (fresh == statuses) return
        statuses = fresh
        ApplicationManager.getApplication().invokeLater({ listeners.forEach { it() } }, ModalityState.any(), project.disposed)
    }

    private fun compute(selected: Collection<Change>?): List<ChangedDeclaration> {
        if (project.isDisposed) return emptyList()
        val manager = ChangeListManager.getInstance(project)
        val changes = (selected ?: manager.allChanges).filter { it.beforeRevision?.file.isKotlin() || it.afterRevision?.file.isKotlin() }
        val unversioned = if (selected == null) manager.unversionedFilesPaths.filter { it.isKotlin() } else emptyList()

        // Old contents come from the VCS (possibly running git), so they are read outside any read action.
        val inputs = changes.mapNotNull { change ->
            val before = change.beforeRevision
            val beforeText = try {
                before?.content?.let(StringUtil::convertLineSeparators)
            } catch (e: VcsException) {
                LOG.warn("Cannot read ${before?.file?.path} from VCS", e)
                return@mapNotNull null
            }
            Input(before?.file, beforeText, change.afterRevision?.file)
        } + unversioned.map { Input(null, null, it) }

        return try {
            ReadAction.nonBlocking(Callable { inputs.flatMap(::compare).distinctBy { it.id } })
                .expireWith(this)
                .executeSynchronously()
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: Exception) {
            LOG.warn("Cannot compute the declarations touched by uncommitted changes", e)
            emptyList()
        }
    }

    private class Input(val beforePath: FilePath?, val beforeText: String?, val afterPath: FilePath?)

    private fun compare(input: Input): List<ChangedDeclaration> {
        val analyzer = NodeAnalyzer(project)
        val before = input.beforeText?.let { text -> KtPsiFactory(project).createFile(input.beforePath?.name ?: "Before.kt", text) }
        val after = input.afterPath?.virtualFile?.takeIf { it.isValid }?.let { PsiManager.getInstance(project).findFile(it) as? KtFile }
        if (before == null && after == null) return emptyList()
        return ChangedDeclarations.compare(before, after) { declaration, side ->
            val path = if (side == ChangedDeclarations.Side.BEFORE) input.beforePath?.path else input.afterPath?.path
            analyzer.nodeId(declaration, path)
        }
    }

    private fun FilePath?.isKotlin() = this != null && name.endsWith(".kt")

    override fun dispose() = Unit

    companion object {
        private val LOG = logger<UncommittedChangesService>()
        private const val REFRESH_DELAY_MS = 500

        fun getInstance(project: Project): UncommittedChangesService = project.getService(UncommittedChangesService::class.java)
    }
}
