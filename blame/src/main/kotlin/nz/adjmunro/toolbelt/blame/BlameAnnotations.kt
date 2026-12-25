package nz.adjmunro.toolbelt.blame

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.FileStatus
import com.intellij.openapi.vcs.FileStatusManager
import com.intellij.openapi.vcs.impl.LineStatusTrackerManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.vcsUtil.VcsUtil
import git4idea.annotate.GitAnnotationProvider
import git4idea.annotate.GitFileAnnotation
import git4idea.repo.GitRepositoryManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.jetbrains.annotations.VisibleForTesting
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Blame for lines of open documents.
 *
 * The annotations live in the Git plugin's own cache, which is bounded, is keyed by path and by the last
 * commit that touched the file, and is shared with the Annotate gutter. This class adds two things: it runs
 * Git in the background, and it remembers files Git had no answer for, so they are not asked about again
 * on every caret move.
 */
@Service(Service.Level.PROJECT)
class BlameAnnotations(private val project: Project, private val scope: CoroutineScope) {
    private class NoAnswer(val head: String, val path: FilePath, val at: TimeMark)

    /** Loads by file. The ones in [waiting] have not started Git yet. */
    private val loads = ConcurrentHashMap<VirtualFile, Job>()
    private val waiting: MutableSet<VirtualFile> = ConcurrentHashMap.newKeySet()
    private val noAnswers = ConcurrentHashMap<VirtualFile, NoAnswer>()

    // Switching quickly through tabs must not start a pile of Git processes.
    private val gitProcesses = Semaphore(2)

    /** Tests move it on by a minute. */
    @VisibleForTesting
    @Volatile
    internal var clock: TimeSource = TimeSource.Monotonic

    private val provider get() = project.service<GitAnnotationProvider>()

    /** Only reads memory, so it is cheap enough for the EDT. Never starts Git. */
    @RequiresEdt
    fun blame(document: Document, line: Int): LineBlame {
        if (!BlameFeature.isEnabled) return LineBlame.Nothing
        val file = FileDocumentManager.getInstance().getFile(document) ?: return LineBlame.Nothing
        val head = headFor(file, document) ?: return LineBlame.Nothing
        if (line !in 0 until document.lineCount) return LineBlame.Nothing

        val annotation = provider.getFromCache(file) as? GitFileAnnotation
            ?: return if (hasNoAnswer(file, head)) LineBlame.Nothing else LineBlame.NotLoaded
        return when (val headLine = lineInHead(document, file, line, annotation.lineCount)) {
            CHANGED -> LineBlame.Uncommitted
            UNKNOWN -> LineBlame.NotReady
            else -> commit(annotation, headLine)
        }
    }

    /** Starts Git in the background unless it is already busy with [file]. Calls [onDone] on any thread. */
    @RequiresEdt
    fun load(file: VirtualFile, onDone: () -> Unit) {
        val head = headOf(file) ?: return
        val path = committedPath(file)
        if (loads.containsKey(file)) return
        val job = scope.launch(Dispatchers.IO, CoroutineStart.LAZY) {
            gitProcesses.withPermit {
                waiting.remove(file)
                try {
                    // The provider's annotate() also loads the whole file history. This only runs blame.
                    coroutineToIndicator { provider.populateCache(file) }
                } catch (e: CancellationException) {
                    ensureActive()
                } catch (e: Exception) {
                    LOG.info("No blame for ${file.path}: ${e.message}")
                }
            }
            if (provider.getFromCache(file) == null) {
                if (noAnswers.size >= MAX_NO_ANSWERS) noAnswers.clear()
                noAnswers[file] = NoAnswer(head, path, clock.markNow())
            }
        }
        loads[file] = job
        waiting += file
        job.invokeOnCompletion {
            waiting.remove(file)
            loads.remove(file, job)
            // Also after a cancelled load. The user may have come back to the file in the meantime.
            onDone()
        }
        job.start()
    }

    /**
     * Drops loads for files the user has moved away from, if Git has not started on them. Cancelling later
     * is worse than waiting: the Git plugin leaves the process running and throws its result away.
     */
    fun cancelWaitingLoads(except: VirtualFile?) {
        for (file in waiting) if (file != except) loads[file]?.cancel()
    }

    fun cancelAllLoads() = loads.values.forEach { it.cancel() }

    fun forgetFailures() = noAnswers.clear()

    /** The commit checked out in [file]'s repository, or null when blame makes no sense for it. */
    private fun headFor(file: VirtualFile, document: Document): String? {
        if (!file.isValid || !file.isInLocalFileSystem || file.fileType.isBinary) return null
        // Only the start of a huge file is in the editor.
        if (FileDocumentManager.getInstance().isPartialPreviewOfALargeFile(document)) return null
        val status = FileStatusManager.getInstance(project).getStatus(file)
        if (status == FileStatus.ADDED || status == FileStatus.UNKNOWN || status == FileStatus.IGNORED) return null
        return headOf(file)
    }

    private fun headOf(file: VirtualFile): String? =
        GitRepositoryManager.getInstance(project).getRepositoryForFileQuick(file)?.currentRevision

    /** The path in HEAD. For a renamed file, the IDE only learns the old one when its change list is up to date. */
    private fun committedPath(file: VirtualFile): FilePath = VcsUtil.getLastCommitPath(project, VcsUtil.getFilePath(file))

    /** Tried again after a minute, because a failure can be passing, such as a locked repository. */
    private fun hasNoAnswer(file: VirtualFile, head: String): Boolean {
        val noAnswer = noAnswers[file] ?: return false
        return noAnswer.head == head && noAnswer.path == committedPath(file) && noAnswer.at.elapsedNow() < 60.seconds
    }

    /**
     * Maps a line of the document, unsaved edits included, to its line in HEAD.
     *
     * This is what UpToDateLineNumberProvider does, plus the question it leaves out: whether the IDE has
     * HEAD's text yet. Without that it returns the same line number, which would blame the wrong commit.
     */
    private fun lineInHead(document: Document, file: VirtualFile, line: Int, headLines: Int): Int {
        val tracker = LineStatusTrackerManager.getInstance(project).getLineStatusTracker(document)
        if (tracker != null && tracker.isOperational()) {
            return tracker.readLock {
                when {
                    !tracker.isValid() || !sameLength(tracker.vcsDocument, headLines) -> UNKNOWN
                    // Negative for a line that is not in HEAD.
                    else -> tracker.transferLineToVcs(line, false).let { if (it < 0) CHANGED else it }
                }
            }
        }
        // The IDE does not load HEAD's text for a file with no changes.
        val unchanged = FileStatusManager.getInstance(project).getStatus(file) == FileStatus.NOT_CHANGED &&
            !FileDocumentManager.getInstance().isFileModified(file)
        return if (unchanged && sameLength(document, headLines)) line else UNKNOWN
    }

    /**
     * Just after a commit or checkout, the annotation and the document can briefly be from different
     * revisions. Git does not count the empty line after a final line break. The editor does.
     */
    private fun sameLength(document: Document, headLines: Int): Boolean {
        val lines = document.lineCount
        return lines == headLines || lines == headLines + 1 && document.getLineStartOffset(lines - 1) == document.textLength
    }

    private fun commit(annotation: GitFileAnnotation, line: Int): LineBlame {
        // Null on the empty line after the final line break.
        val info = annotation.getLineInfo(line) ?: return LineBlame.Nothing
        return LineBlame.Committed(
            hash = info.revisionNumber.asString(),
            author = info.author,
            date = info.authorDate.toInstant(),
            subject = info.subject,
            root = annotation.root,
        )
    }

    private companion object {
        const val CHANGED = -1
        const val UNKNOWN = -2
        const val MAX_NO_ANSWERS = 100
        val LOG = logger<BlameAnnotations>()
    }
}
