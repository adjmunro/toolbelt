package nz.adjmunro.toolbelt.brackets

import com.intellij.lang.ASTNode
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.PlatformTestUtil
import java.awt.image.BufferedImage
import kotlin.system.measureNanoTime

/**
 * Prints timings for a Kotlin file of about 5,000 lines. Times vary by machine, so the assertions are on
 * the amount of work instead: a keystroke must not touch the rest of the file.
 */
class PerformanceTest : BracketsTestCase() {
    private val service get() = project.service<BracketsService>()

    fun `test an edit in a large file leaves every other highlighter alone`() {
        val unit = """
            |    fun load%d(key: String, fallback: () -> List<Map<String, Int>>): List<Int> {
            |        val rows = cache[key] ?: run {
            |            val fresh = fallback().filter { row -> row.size > 2 && row.isNotEmpty() }
            |            if (fresh.any { it.values.any { value -> value < 3 } }) {
            |                println("loaded ${'$'}{fresh.map { it.hashCode() }} (${'$'}key)")
            |            }
            |            fresh.also { cache.put(key, it) }
            |        }
            |        return rows.sortedWith(compareBy({ it.hashCode() }, { it.toString() })).map { it.size }
            |    }
            |
        """.trimMargin()
        val text = "class Big(val cache: MutableMap<String, List<Map<String, Int>>>) {\n" +
            (0 until 454).joinToString("\n") { unit.format(it) } + "}\n"
        myFixture.configureByText("a.kt", text)
        val editor = myFixture.editor as EditorEx
        EditorTestUtil.setEditorVisibleSize(editor, 120, 60)
        val document = editor.document
        val file = myFixture.file
        file.node.let { walk(it) } // The IDE's own passes build the whole tree anyway.

        val data = settings.state
        report("scan, whole file", 50) { BracketScanner.scan(file, document, data, 4) }
        report("for comparison: depth by walking up from each bracket", 20) { depthsByWalkingUp(file.node) }
        val plainTyping = typing("keystroke on the EDT without our highlighters")

        val quietCaret = caretMoves("feature not started yet")
        val first = inBackground { measureNanoTime { service.update(file, editor) } }
        println("PERF ${document.lineCount} lines, ${document.textLength / 1024} KB, ${brackets().size} brackets, ${guides().size} guides")
        println("PERF first pass, off the EDT: ${first / 1000} us")
        println("PERF first pass, on the EDT: ${measureNanoTime { service.updateScopes(document) } / 1000} us")
        typing("keystroke on the EDT with our highlighters", plainTyping)

        val at = document.text.indexOf("return", document.textLength / 2)
        val update = LongArray(40)
        val scopes = LongArray(40)
        for (i in update.indices) {
            val before = documentHighlighters().toSet()
            edit { document.insertString(at, "f(1)\n        ") }
            update[i] = inBackground { measureNanoTime { service.update(file, editor) } }
            scopes[i] = measureNanoTime { service.updateScopes(document) }
            val after = documentHighlighters().toSet()
            assertEquals("only the two new brackets are added", 2, (after - before).size)
            assertEmpty(before - after)
        }
        print("pass after an edit, off the EDT", update)
        print("pass after an edit, on the EDT", scopes)

        inBackground { print("pass with nothing changed, off the EDT", LongArray(200) { measureNanoTime { service.update(file, editor) } }) }
        report("pass with nothing changed, on the EDT", 200) { service.updateScopes(document) }
        val undone = LongArray(20) {
            deleteAndUndo("f(1)\n        ")
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            inBackground { measureNanoTime { service.update(file, editor) } }
        }
        print("pass after an undone deletion, off the EDT", undone)

        caretMoves("restrained mode off", quietCaret)
        change { copy(restrained = true) }
        inBackground { service.update(file, editor) }
        service.updateScopes(document)
        caretMoves("restrained mode on", quietCaret)
        change { copy(restrained = false) }

        val clip = editor.scrollingModel.visibleArea
        val image = BufferedImage(clip.width, clip.height, BufferedImage.TYPE_INT_RGB)
        val visible = editor.calculateVisibleRange()
        val shown = guides().filter { it.startOffset < visible.endOffset && it.endOffset > visible.startOffset }
        report("painting ${shown.size} guides on a full screen of ${clip.height / editor.lineHeight} lines", 50) {
            val g = image.createGraphics()
            g.translate(0, -clip.y)
            g.setClip(clip)
            for (guide in shown) guide.customRenderer!!.paint(editor, guide, g)
            g.dispose()
        }

        // The worst case: one bracket at the top puts every other one a level deeper.
        edit {
            document.insertString(document.textLength, "}")
            document.insertString(0, "object O {")
        }
        val wrap = inBackground { measureNanoTime { service.update(file, editor) } }
        println("PERF wrapping the whole file recolours ${brackets().size}, off the EDT: ${wrap / 1000} us")
    }

    private fun <T> inBackground(action: () -> T): T = PlatformTestUtil.waitForFuture(
        ApplicationManager.getApplication().executeOnPooledThread<T> { runReadActionBlocking(action) }, 60_000,
    )

    private fun caretMoves(name: String, baseline: Pair<Long, Long>? = null): Pair<Long, Long> {
        val editor = myFixture.editor
        val text = editor.document.text
        val line = editor.document.lineCount / 2
        editor.scrollingModel.scrollVertically(editor.visualLineToY(line - 10))
        val inside = text.indexOf("filter", editor.document.getLineStartOffset(line))
        val elsewhere = text.indexOf("sortedWith", inside)
        var i = 0
        val within = report("caret move within a scope, $name", 200) { editor.caretModel.moveToOffset(inside + i++ % 5) }
        val across = report("caret move between scopes, $name", 200) { editor.caretModel.moveToOffset(if (i++ % 2 == 0) inside else elsewhere) }
        if (baseline != null) println("PERF   added by us: ${(within - baseline.first) / 1000.0} us within, ${(across - baseline.second) / 1000.0} us between")
        return within to across
    }

    fun `test the caret on one huge line only fades brackets on screen`() {
        change { copy(restrained = true) }
        val json = "{" + (0 until 12_000).joinToString(",") { "\"k$it\":{\"a\":[1,{\"b\":[2]}]}" } + "}"
        myFixture.configureByText("a.json", json)
        val editor = myFixture.editor
        EditorTestUtil.setEditorVisibleSize(editor, 120, 50)
        inBackground { service.update(myFixture.file, editor) }
        service.updateScopes(editor.document)
        val spots = listOf(json.indexOf("[2]") + 1, json.indexOf("\"k5\""), json.indexOf("[2]", 200) + 1, json.indexOf("\"k7\""))
        var i = 0
        change { copy(restrained = false) }
        report("caret move on one line of ${json.length / 1024} KB, restrained mode off", 40) {
            editor.caretModel.moveToOffset(spots[i++ % spots.size])
        }
        change { copy(restrained = true) }
        inBackground { service.update(myFixture.file, editor) }
        service.updateScopes(editor.document)
        report("caret move on one line of ${json.length / 1024} KB, restrained mode on", 40) {
            editor.caretModel.moveToOffset(spots[i++ % spots.size])
        }
        editor.caretModel.moveToOffset(spots.first())
        // The IDE soft-wraps such a line, so a full screen of it holds nearly 2,000 brackets.
        assertTrue("${fades().size} of ${brackets().size}", fades().size in 1..brackets().size / 20)
    }

    private fun typing(name: String, baseline: Long? = null): Long {
        val document = myFixture.editor.document
        val at = document.text.indexOf("return", document.textLength / 2)
        val times = LongArray(200)
        WriteCommandAction.runWriteCommandAction(project) {
            for (i in times.indices) {
                times[i] = measureNanoTime { document.insertString(at, "x") }
                document.deleteString(at, at + 1)
            }
        }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        return print(name, times).also { if (baseline != null) println("PERF   added by us: ${(it - baseline) / 1000.0} us") }
    }

    private fun edit(action: () -> Unit) {
        WriteCommandAction.runWriteCommandAction(project, action)
        PsiDocumentManager.getInstance(project).commitAllDocuments()
    }

    private fun report(name: String, times: Int, action: () -> Unit) = print(name, LongArray(times) { measureNanoTime(action) })

    private fun print(name: String, nanos: LongArray): Long {
        nanos.sort()
        val median = nanos[nanos.size / 2]
        println("PERF $name: median ${median / 1000.0} us, worst ${nanos.last() / 1000} us")
        return median
    }

    private fun walk(node: ASTNode): Int {
        var count = 1
        var child = node.firstChildNode
        while (child != null) {
            count += walk(child)
            child = child.treeNext
        }
        return count
    }

    /** What an Annotator would do: for each bracket, count the ancestors that hold brackets of their own. */
    private fun depthsByWalkingUp(root: ASTNode): Int {
        val grammar = BracketGrammar.of(myFixture.file)!!
        var total = 0
        fun visit(node: ASTNode) {
            val first = node.firstChildNode
            if (first == null && grammar.role(node.elementType) != null) {
                var ancestor = node.treeParent
                while (ancestor != null) {
                    var child = ancestor.firstChildNode
                    while (child != null) {
                        if (grammar.role(child.elementType) != null) {
                            total++
                            break
                        }
                        child = child.treeNext
                    }
                    ancestor = ancestor.treeParent
                }
            }
            var child = first
            while (child != null) {
                visit(child)
                child = child.treeNext
            }
        }
        visit(root)
        return total
    }
}
