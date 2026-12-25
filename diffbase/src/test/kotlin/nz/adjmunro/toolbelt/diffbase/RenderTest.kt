package nz.adjmunro.toolbelt.diffbase

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.impl.EditorColorsSchemeImpl
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.JDOMUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.ui.JBColor
import com.intellij.util.ui.UIUtil
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.swing.JTree

/**
 * Paints a real editor and a real Android view to `diffbase/build/shots`. The assertions only prove that
 * the pictures show the highlights. Whether they look good needs eyes.
 */
class RenderTest : GitTestCase() {
    fun `test an editor with every kind of difference`() {
        val editor = openDiff("Repository.kt", KOTLIN_BASE, KOTLIN)
        editor.caretModel.moveToOffset(editor.document.text.indexOf("cache.put"))
        shoot("kotlin", editor, 820)
    }

    fun `test a selection over the highlights`() {
        val editor = openDiff("Repository.kt", KOTLIN_BASE, KOTLIN)
        val text = editor.document.text
        editor.selectionModel.setSelection(text.indexOf("val rows"), text.indexOf("return rows"))
        shoot("kotlin-selection", editor, 820)
    }

    fun `test the selection and the caret's row stay visible on new lines`() {
        val editor = openDiff("a.txt", "first\nlast\n", "first\nupper line\nlower line\nlast\n")
        editor.settings.isCaretRowShown = true
        val scheme = editor.colorsScheme
        val new = DiffColors.attributes(scheme, DiffColors.NEW_LINE).backgroundColor
        val row = DiffColors.onCaretRow(new, scheme, scheme.getColor(EditorColors.CARET_ROW_COLOR))
        assertFalse(new == row)
        fun check(upper: Color?, lower: Color?) =
            assertEquals(listOf(upper, lower), listOf(background(editor, "upper line"), background(editor, "lower line")))
        fun put(text: String) = editor.caretModel.moveToOffset(editor.document.text.indexOf(text))
        put("first")
        check(new, new)
        put("upper")
        check(row, new)
        put("lower")
        check(new, row)
        editor.settings.isCaretRowShown = false
        put("upper")
        check(new, new)

        val start = editor.document.text.indexOf("lower line")
        editor.selectionModel.setSelection(start, start + "lower line".length)
        check(new, scheme.getColor(EditorColors.SELECTION_BACKGROUND_COLOR))
    }

    fun `test soft wraps and tabs`() {
        val editor = openDiff("Wrap.kt", WRAP_BASE, WRAP)
        editor.settings.isUseSoftWraps = true
        shoot("kotlin-wrap", editor, 460)
    }

    fun `test XML`() = shoot("xml", openDiff("strings.xml", XML_BASE, XML), 820)

    fun `test the Android view`() {
        repo.write("app/src/main/AndroidManifest.xml", "<manifest package=\"com.example\"/>")
        for (name in listOf("MainActivity", "Repository", "OldRepository", "Theme")) {
            repo.write("app/src/main/java/com/example/$name.kt", "class $name\n")
        }
        repo.write("app/src/main/java/com/example/legacy/Migration.kt", "class Migration\n")
        for (name in listOf("values/strings.xml", "values-de/strings.xml", "layout/main.xml", "layout/old_main.xml")) {
            repo.write("app/src/main/res/$name", "<x/>\n")
        }
        repo.commit("a")
        repo.write("app/src/main/java/com/example/Repository.kt", "class Repository { val a = 1 }\n")
        repo.write("app/src/main/java/com/example/Cache.kt", "class Cache\n")
        repo.write("app/src/main/res/values/strings.xml", "<x></x>\n")
        repo.delete("app/src/main/java/com/example/OldRepository.kt")
        repo.delete("app/src/main/java/com/example/legacy/Migration.kt")
        Files.delete(repo.path.resolve("app/src/main/java/com/example/legacy"))
        repo.delete("app/src/main/res/layout/old_main.xml")
        register()
        AndroidProject.setUp(module, file("app"), testRootDisposable)
        pick(Base.Uncommitted)

        val pane = AndroidPane(project)
        Disposer.register(testRootDisposable, pane)
        val component = pane.createComponent()
        PlatformTestUtil.expandAll(pane.tree)
        PlatformTestUtil.waitWhileBusy(pane.tree)
        val tree: JTree = pane.tree
        component.size = Dimension(420, tree.preferredSize.height + 10)
        save("android-view-light", paint(component))
        assertShows(paint(component), DiffColors.treeColor(DiffColors.DELETED_FILE)!!)
        // The test IDE has no dark theme, so this borrows the new UI's two main colours.
        try {
            JBColor.setDark(true)
            tree.background = Color(0x2B2D30)
            tree.foreground = Color(0xDFE1E5)
            save("android-view-dark", paint(component))
        } finally {
            JBColor.setDark(false)
        }
    }

    private fun openDiff(name: String, base: String, current: String): EditorImpl {
        repo.commit("a", name, base)
        repo.write(name, current)
        register()
        pick(Base.Uncommitted)
        return open(name) as EditorImpl
    }

    private fun shoot(name: String, editor: EditorImpl, width: Int) {
        for (theme in listOf("light", "dark")) {
            val scheme = loadScheme(theme)
            editor.colorsScheme = scheme
            editor.highlighter = EditorHighlighterFactory.getInstance().createEditorHighlighter(FileDocumentManager.getInstance().getFile(editor.document)!!, scheme, project)
            editor.settings.isCaretRowShown = true
            editor.component.size = Dimension(width, 100)
            layOut(editor.component)
            ApplicationManager.getApplication().messageBus.syncPublisher(EditorColorsManager.TOPIC).globalSchemeChange(scheme)
            settle()
            val height = editor.contentComponent.preferredSize.height
            editor.component.size = Dimension(width, height)
            layOut(editor.component)
            val image = paint(editor.component)
            save("$name-$theme", image)
            assertShows(image, DiffColors.attributes(scheme, DiffColors.OLD_LINE).backgroundColor)
            assertShows(image, DiffColors.attributes(scheme, DiffColors.NEW_LINE).backgroundColor)
        }
    }

    /** The most common colour behind [text]. */
    private fun background(editor: EditorImpl, text: String): Color {
        val component = editor.contentComponent
        component.size = Dimension(820, component.preferredSize.height)
        val image = paint(component)
        val start = editor.offsetToXY(editor.document.text.indexOf(text))
        val end = editor.offsetToXY(editor.document.text.indexOf(text) + text.length)
        val pixels = (start.x * SCALE until end.x * SCALE).flatMap { x ->
            (start.y * SCALE until (start.y + editor.lineHeight) * SCALE).map { y -> image.getRGB(x, y) }
        }
        return Color(pixels.groupingBy { it }.eachCount().maxBy { it.value }.key)
    }

    private fun assertShows(image: BufferedImage, color: Color) {
        val colors = (0 until image.width).flatMap { x -> (0 until image.height).map { y -> image.getRGB(x, y) } }.toSet()
        assertTrue("$color is in the picture", color.rgb in colors)
    }

    /** The new UI's own scheme, which the test IDE knows nothing of. It only registers the two base schemes. */
    private fun loadScheme(theme: String): EditorColorsScheme {
        val parent = EditorColorsManager.getInstance().getScheme(if (theme == "light") "Default" else "Darcula")
        val xml = EditorImpl::class.java.getResourceAsStream("/themes/expUI/expUI_${theme}Scheme.xml")!!
        return EditorColorsSchemeImpl(parent).apply { readExternal(JDOMUtil.load(xml)) }
    }

    /** Nothing here has a window, so nobody else asks for a layout. */
    private fun layOut(component: Component) {
        component.doLayout()
        if (component is Container) component.components.forEach(::layOut)
    }

    private fun paint(component: Component): BufferedImage {
        layOut(component)
        val image = BufferedImage(component.width * SCALE, component.height * SCALE, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.scale(SCALE.toDouble(), SCALE.toDouble())
        g.color = UIUtil.getTreeBackground()
        g.fillRect(0, 0, component.width, component.height)
        g.clipRect(0, 0, component.width, component.height)
        component.paint(g)
        g.dispose()
        return image
    }

    private fun save(name: String, image: BufferedImage) {
        val path = Path.of(System.getProperty("user.dir"), "build", "shots", "$name.png")
        Files.createDirectories(path.parent)
        ImageIO.write(image, "png", path.toFile())
    }

    companion object {
        private const val SCALE = 2

        private val KOTLIN_BASE = """
            package demo

            import java.io.File
            import java.util.Date

            /** Keeps rows in memory. */
            class Repository<T : Any>(private val cache: MutableMap<String, List<T>>) {
                fun load(key: String, fallback: () -> List<T>): List<T> {
                    val rows = cache[key] ?: fallback()
                    println("loaded " + rows.size + " rows for " + key)
                    return rows.sortedBy { it.hashCode() }
                }

                // Nobody calls this any more.
                @Deprecated("Use load")
                fun loadAll(): List<T> {
                    return cache.values.flatten()
                }

                private val limit = 100
            }
        """.trimIndent() + "\n"

        private val KOTLIN = """
            package demo

            import java.io.File

            /** Keeps rows in memory. */
            class Repository<T : Any>(private val cache: MutableMap<String, List<T>>) {
                fun load(key: String, limit: Int, fallback: () -> List<T>): List<T> {
                    val rows = cache[key] ?: run {
                        val fresh = fallback().filter { it.toString().isNotEmpty() }
                        cache.put(key, fresh)
                        fresh
                    }
                    println("loaded ${'$'}{rows.size} rows for ${'$'}key")
                    return rows.sortedBy { it.hashCode() }.take(limit)
                }

                private val limit = 250

                /** New in this branch. */
                fun clear() {
                    cache.clear() // "all" of it
                }
            }
        """.trimIndent() + "\n"

        private const val WRAP_BASE = "class A {\n\tfun a() {\n\t\tprintln(\"an old line that is much too long for this narrow editor\", listOf(1, 2, 3), 4)\n\t\tval x = 1\n\t}\n}\n"
        private const val WRAP = "class A {\n\tfun a() {\n\t\tprintln(\"a new line that is much too long for this narrow editor\", listOf(1, 2, 3), 5)\n\t\tval y = 2\n\t\tval x = 1\n\t}\n}\n"

        private const val XML_BASE = "<resources>\n    <string name=\"app\">Old name</string>\n    <string name=\"gone\">Gone</string>\n    <string name=\"ok\">OK</string>\n</resources>\n"
        private const val XML = "<resources>\n    <string name=\"app\">New name</string>\n    <string name=\"ok\">OK</string>\n    <string name=\"added\">Added</string>\n</resources>\n"
    }
}
