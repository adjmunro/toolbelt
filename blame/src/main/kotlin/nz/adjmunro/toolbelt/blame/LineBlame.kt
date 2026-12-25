package nz.adjmunro.toolbelt.blame

import com.intellij.openapi.vfs.VirtualFile
import java.time.Instant

/** What is known about one line of an open document. */
sealed interface LineBlame {
    data class Committed(
        val hash: String,
        val author: String,
        val date: Instant,
        val subject: String,
        val root: VirtualFile,
    ) : LineBlame

    /** The line was added or edited since HEAD, saved or not. */
    data object Uncommitted : LineBlame

    /** Not something Git can blame. Stay quiet. */
    data object Nothing : LineBlame

    /** Git has not been asked yet. */
    data object NotLoaded : LineBlame

    /** The IDE has not finished comparing the document with HEAD. Ask again shortly. */
    data object NotReady : LineBlame
}
