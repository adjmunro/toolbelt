package nz.adjmunro.toolbelt.catalogs

import com.intellij.codeInsight.hint.HintManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadConstraint
import com.intellij.openapi.application.constrainedReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.toml.lang.psi.TomlFile
import org.toml.lang.psi.TomlHeaderOwner
import org.toml.lang.psi.TomlLiteral
import org.toml.lang.psi.TomlTable
import org.toml.lang.psi.ext.TomlLiteralKind
import org.toml.lang.psi.ext.kind

/** Some entries that touch each other, and the order they should be in. Each is the text of whole lines, without the last line break. */
internal class Rearrangement(private val text: CharSequence, private val now: List<TextRange>, private val sorted: List<TextRange>) {
    val range: TextRange get() = TextRange(now.first().startOffset, now.last().endOffset)

    /** What belongs in [range]. It is as long as what is there. */
    val newText: String get() = sorted.joinToString("\n") { it.subSequence(text) }

    /** Where something at [offset] ends up. */
    fun moved(offset: Int): Int {
        val block = now.firstOrNull { it.containsOffset(offset) } ?: return offset
        val before = sorted.takeWhile { it != block }.sumOf { it.length + 1 }
        return range.startOffset + before + offset - block.startOffset
    }
}

/**
 * Sorts entries by name between blank lines. It works on whole lines, so that everything on them stays as it is.
 * Tables, and entries that only describe another one, as those of `[libraries.okio]` do, stay where they are.
 */
internal object CatalogSorter {
    /** As Gradle sees a name, `-`, `_` and `.` are the same. */
    private val BY_NAME = compareBy(String.CASE_INSENSITIVE_ORDER, Accessors::normalise)

    /**
     * What has to change in every table, or in those that [selection] touches if there is one. Null if the file has a
     * syntax error, as then nobody knows where an entry ends.
     */
    fun plan(file: TomlFile, selection: List<TextRange> = emptyList()): List<Rearrangement>? {
        if (PsiTreeUtil.hasErrorElements(file) || hasOpenString(file)) return null
        val text = file.viewProvider.contents
        val lines = Lines(text)
        val headers = file.children.filterIsInstance<TomlHeaderOwner>()
        val changes = ArrayList<Rearrangement>()
        for ((index, table) in headers.withIndex()) {
            if (table !is TomlTable || table.header.key?.segments?.size != 1) continue
            val start = table.header.textRange.startOffset
            val end = headers.getOrNull(index + 1)?.header?.textRange?.startOffset ?: text.length
            if (selection.isNotEmpty() && selection.none { it.startOffset < end && start < it.endOffset }) continue
            val body = lines.at(start) + 1..if (end == text.length) lines.last else lines.at(end) - 1
            changes += sort(table, body, lines) ?: return null
        }
        return changes
    }

    /** The parser lets a string without its last quote pass. */
    private fun hasOpenString(file: TomlFile) = PsiTreeUtil.findChildrenOfType(file, TomlLiteral::class.java)
        .any { literal -> (literal.kind as? TomlLiteralKind.String)?.let { it.offsets.closeDelim == null } == true }

    private class Entry(val name: String, val lines: IntRange)

    /** Null if two entries share a line, which TOML doesn't allow. */
    private fun sort(table: TomlTable, body: IntRange, lines: Lines): List<Rearrangement>? {
        val entries = table.entries.map { entry ->
            val name = entry.key.segments.firstOrNull()?.name ?: return null
            Entry(name, lines.at(entry.textRange.startOffset)..lines.at(entry.textRange.endOffset))
        }
        if (entries.zipWithNext().any { (a, b) -> a.lines.last >= b.lines.first } || entries.any { it.lines.first !in body }) return null

        val sections = ArrayList<Section>()
        var section = Section().also(sections::add)
        var comment: Int? = null
        val byLine = entries.associateBy { it.lines.first }
        var line = body.first
        while (line <= body.last) {
            val entry = byLine[line]
            when {
                entry != null -> {
                    section.add(entry, comment ?: line)
                    comment = null
                    line = entry.lines.last
                }
                lines.isBlank(line) -> {
                    section = Section().also(sections::add)
                    comment = null
                }
                comment == null -> comment = line
            }
            line++
        }
        return sections.mapNotNull { it.sorted(lines) }
    }

    /** The entries up to a blank line, each with the comment right above it. */
    private class Section {
        private val entries = ArrayList<Entry>()
        /** The first line of each, with its comment. */
        private val starts = ArrayList<Int>()

        fun add(entry: Entry, start: Int) {
            entries += entry
            starts += start
        }

        fun sorted(lines: Lines): Rearrangement? {
            if (entries.size < 2) return null
            // The title of a section stays at its top. It can only be one if no other entry has a comment.
            if (entries.indices.drop(1).none(::hasComment) && hasTitle(lines)) starts[0] = entries[0].lines.first
            val order = entries.indices.sortedWith(compareBy(BY_NAME) { entries[it].name })
            val moved = entries.indices.filter { order[it] != it }.ifEmpty { return null }
            val affected = moved.first()..moved.last()
            fun textOf(index: Int) = lines.range(starts[index]..entries[index].lines.last)
            return Rearrangement(lines.text, affected.map(::textOf), affected.map { textOf(order[it]) })
        }

        private fun hasComment(index: Int) = starts[index] < entries[index].lines.first

        /** `# Compose`, but not a remark about the first entry, which is longer, a whole sentence or a link. */
        private fun hasTitle(lines: Lines): Boolean {
            if (starts[0] != entries[0].lines.first - 1) return false
            val text = lines.range(starts[0]..starts[0]).substring(lines.text.toString()).trim().trimStart('#').trim()
            return text.split(WORD_BREAK).size <= MAX_TITLE_WORDS && !text.endsWith('.') && !LINK.containsMatchIn(text)
        }

        private companion object {
            const val MAX_TITLE_WORDS = 5
            val WORD_BREAK = Regex("\\s+")
            val LINK = Regex("://|\\bwww\\.")
        }
    }

    /** The IDE has `\n` at the end of every line, whatever is in the file. */
    private class Lines(val text: CharSequence) {
        private val starts = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
        val last: Int get() = starts.lastIndex

        fun at(offset: Int): Int = starts.binarySearch(offset).let { if (it >= 0) it else -it - 2 }
        fun range(lines: IntRange) = TextRange(starts[lines.first], if (lines.last == last) text.length else starts[lines.last + 1] - 1)
        fun isBlank(line: Int) = range(line..line).subSequence(text).isBlank()
    }
}

/** Sorts the catalogue in an editor. */
@Service(Service.Level.PROJECT)
internal class CatalogSorting(private val project: Project, private val scope: CoroutineScope) {
    fun sort(editor: Editor): Job {
        val selection = editor.caretModel.allCarets.filter { it.hasSelection() }.map { it.selectionRange }
        return scope.launch {
            do {
                val isDone = trySorting(editor, selection)
            } while (!isDone) // Someone typed in the meantime.
        }
    }

    private class Plan(val file: PsiFile, val changes: List<Rearrangement>?, val stamp: Long)

    private suspend fun trySorting(editor: Editor, selection: List<TextRange>): Boolean {
        val plan = constrainedReadAction(ReadConstraint.withDocumentsCommitted(project)) {
            CatalogFiles.asCatalog(PsiDocumentManager.getInstance(project).getPsiFile(editor.document))
                ?.let { Plan(it, CatalogSorter.plan(it, selection), editor.document.modificationStamp) }
        } ?: return true
        return withContext(Dispatchers.EDT) {
            when {
                editor.isDisposed -> true
                editor.document.modificationStamp != plan.stamp -> false
                else -> {
                    show(editor, plan, hasSelection = selection.isNotEmpty())
                    true
                }
            }
        }
    }

    private fun show(editor: Editor, plan: Plan, hasSelection: Boolean) {
        when {
            plan.changes == null ->
                HintManager.getInstance().showErrorHint(editor, "The catalogue has a syntax error, so its entries were left as they are.")
            plan.changes.isEmpty() -> HintManager.getInstance().showInformationHint(
                editor, if (hasSelection) "The entries of the selected tables are already sorted." else "The entries are already sorted.",
            )
            else -> WriteCommandAction.writeCommandAction(project, plan.file).withName(SORT_COMMAND).run<Throwable> { apply(editor, plan.changes) }
        }
    }

    private fun apply(editor: Editor, changes: List<Rearrangement>) {
        val carets = editor.caretModel.caretsAndSelections
        val caret = editor.caretModel.offset
        val followsEntry = carets.size == 1 && !editor.selectionModel.hasSelection()
        for (change in changes) editor.document.replaceString(change.range.startOffset, change.range.endOffset, change.newText)
        // Every table is as long as it was, so a selection still covers the same ones.
        if (followsEntry) {
            editor.caretModel.moveToOffset(changes.firstOrNull { it.range.containsOffset(caret) }?.moved(caret) ?: caret)
        } else {
            editor.caretModel.caretsAndSelections = carets
        }
    }

    companion object {
        const val SORT_COMMAND = "Sort Catalogue Entries"
        fun getInstance(project: Project): CatalogSorting = project.service()
    }
}

internal class SortEntriesAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR)
        e.presentation.isEnabledAndVisible = e.project != null && editor != null && !editor.isViewer &&
            CatalogsSettings.isOn { it.sorting } && CatalogFiles.asCatalog(e.getData(CommonDataKeys.PSI_FILE)) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        CatalogSorting.getInstance(e.project ?: return).sort(e.getData(CommonDataKeys.EDITOR) ?: return)
    }
}
