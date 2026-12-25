package nz.adjmunro.toolbelt.mismatch

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.InlayProperties
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.colors.impl.EditorColorsSchemeImpl
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.JDOMUtil
import com.intellij.testFramework.runInEdtAndWait
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.swing.JLabel

/**
 * Paints a real editor to `mismatch/build/shots`, so the look can be checked without opening an IDE. The
 * assertions only prove the pictures show each colour. Whether they look good needs eyes.
 */
class RenderTest : MismatchTestCase() {
    fun `test hints in light and dark`() {
        open(CODE)
        runInEdtAndWait {
            val editor = myFixture.editor as EditorImpl
            editor.scrollPane.viewport.extentSize = Dimension(WIDTH, 2000)
            editor.contentComponent.size = Dimension(WIDTH, 2000)
            val line = editor.document.text.lines().indexOfFirst { "greet(user.name)" in it }
            // Stand-ins for the IDE's own hint and for Git blame.
            editor.addText(line, "  : Unit", 0)
            editor.addText(line, "    Ada Lovelace, 3 weeks ago", Int.MIN_VALUE + 1)

            for (theme in listOf("light", "dark")) {
                val scheme = loadScheme(theme)
                editor.colorsScheme = scheme
                ApplicationManager.getApplication().messageBus.syncPublisher(EditorColorsManager.TOPIC).globalSchemeChange(scheme)
                MismatchInlays.inlays(editor).forEach { it.update() }
                val image = paint(editor)
                save(image, "hints-$theme")
                val colours = (0 until image.width).flatMap { x -> (0 until image.height).map { y -> image.getRGB(x, y) } }.toSet()
                for (role in Segment.Role.entries) {
                    val colour = scheme.getAttributes(MismatchColors.key(role)).foregroundColor
                    assertTrue("$theme shows $role", colour.rgb in colours)
                }
            }
            val hint = MismatchInlays.inlays(editor).first { "Map<" in it.renderer.text }.renderer.hint
            save(paintTooltip(hint.tooltip), "tooltip")
        }
    }

    private fun Editor.addText(line: Int, text: String, priority: Int) {
        val renderer = object : EditorCustomElementRenderer {
            override fun calcWidthInPixels(inlay: Inlay<*>) = contentComponent.getFontMetrics(font()).stringWidth(text)
            override fun paint(inlay: Inlay<*>, g: Graphics, region: Rectangle, attributes: TextAttributes) {
                g.color = Color.GRAY
                g.font = font()
                g.drawString(text, region.x, region.y + ascent)
            }
            private fun font() = colorsScheme.getFont(EditorFontType.PLAIN)
        }
        inlayModel.addAfterLineEndElement(document.getLineEndOffset(line), InlayProperties().priority(priority), renderer)
    }

    /** The new UI's own scheme, which the test IDE knows nothing of. It only registers the two base schemes. */
    private fun loadScheme(theme: String): EditorColorsScheme {
        val parent = EditorColorsManager.getInstance().getScheme(if (theme == "light") "Default" else "Darcula")
        val xml = EditorImpl::class.java.getResourceAsStream("/themes/expUI/expUI_${theme}Scheme.xml")!!
        return EditorColorsSchemeImpl(parent).apply { readExternal(JDOMUtil.load(xml)) }
    }

    private fun paint(editor: EditorImpl): BufferedImage {
        val height = editor.visualLineToYRange(editor.offsetToVisualLine(editor.document.textLength, false))[1] + 10
        return paint(WIDTH, height) { editor.contentComponent.paint(it) }
    }

    private fun paintTooltip(html: String): BufferedImage {
        val label = JLabel(html)
        label.size = label.preferredSize
        return paint(label.width + 20, label.height + 20) {
            it.color = Color.WHITE
            it.fillRect(0, 0, 2000, 2000)
            it.translate(10, 10)
            label.paint(it)
        }
    }

    private fun paint(width: Int, height: Int, draw: (Graphics) -> Unit): BufferedImage {
        val image = BufferedImage(width * SCALE, height * SCALE, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.scale(SCALE.toDouble(), SCALE.toDouble())
        g.clipRect(0, 0, width, height)
        draw(g)
        g.dispose()
        return image
    }

    private fun save(image: BufferedImage, name: String) {
        val folder = Files.createDirectories(Path.of(System.getProperty("user.dir"), "build", "shots"))
        ImageIO.write(image, "png", folder.resolve("$name.png").toFile())
    }

    private companion object {
        const val SCALE = 2
        const val WIDTH = 1080

        val CODE = """
            package demo

            typealias UserId = String
            class User(val name: String?); class UserDto
            class Screen<State, Event>

            fun greet(name: String) {}
            fun resize(width: Int, height: Int) {}
            fun load(): Map<String, List<Int>> = TODO()
            fun fetch(): Result<UserDto> = TODO()

            fun demo(user: User, id: UserId, screen: Screen<Int, String>, sizes: ArrayList<String>) {
                val port: Int = "8080"
                greet(user.name)
                val totals: Map<String, List<Long>> = load()
                val result: Result<User> = fetch()
                val home: Screen<Int, Char> = screen
                val numbers: List<Int> = sizes
                val key: Int = id
                resize("wide", 1.5)
                val onClick: (Int) -> Unit = { text: String -> println(text) }
                val pair: Pair<Int, String> = "a" to 1
                val names: MutableList<String?> = mutableListOf<String>()
                val label: String = when (port) {
                    80 -> "http"
                    443 -> 'x'
                    else -> null
                }
                val total: Int = sizes
                    .map { it.length }
                    .filter { it > 1 }
            }
        """.trimIndent()
    }
}
