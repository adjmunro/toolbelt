package nz.adjmunro.toolbelt.blame

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import java.awt.Color
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.abs

/** Paints a real editor. The pictures are left in blame/build/shots for a person to look at. */
class BlamePaintTest : GitBlameTestCase() {
    fun `test the text is painted dimly after the code in light and dark schemes`() {
        write("Total.kt", "data class Item(val price: Int)\n\nfun total(items: List<Item>): Int {\n    var sum = 0\n    for (item in items) sum += item.price\n    return sum\n}\n")
        commit("Add up prices in one pass, without building a list of them first, so that big orders stay fast", author = "Ada Lovelace", daysAgo = 21)
        openProject()
        val editor = open("Total.kt", line = 4)
        waitFor("inlay", true) { editor.inlineBlame() != null }

        val manager = EditorColorsManager.getInstance()
        val before = manager.globalScheme
        try {
            for ((name, scheme) in listOf("light" to "Classic Light", "dark" to "Darcula")) {
                val colours = checkNotNull(manager.allSchemes.find { it.displayName == scheme }) { "no $scheme in ${manager.allSchemes.map { it.displayName }}" }
                runInEdtAndWait { manager.setGlobalScheme(colours) }
                letEverythingSettle()
                val (image, bounds) = paint(editor)
                save(image, name)
                checkContrast(name, image, bounds, colours)
            }
            editor.type(runInEdtAndGet { editor.document.getLineEndOffset(4) }, " // hot path")
            waitForBlame(editor, "Uncommitted")
            save(paint(editor).first, "uncommitted-dark")
        } finally {
            runInEdtAndWait { manager.setGlobalScheme(before) }
        }
    }

    private fun paint(editor: Editor): Pair<BufferedImage, Rectangle> = runInEdtAndGet {
        val component = editor.contentComponent
        component.setSize(1100, 9 * editor.lineHeight)
        val image = BufferedImage(component.width * 2, component.height * 2, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.scale(2.0, 2.0)
        component.paint(g)
        g.dispose()
        image to checkNotNull(editor.blameInlays().single().bounds)
    }

    /** The strongest text colour is readable against the background, but weaker than the code's. */
    private fun checkContrast(name: String, image: BufferedImage, bounds: Rectangle, scheme: EditorColorsScheme) {
        val background = Color(image.getRGB(bounds.x * 2 + 2, bounds.y * 2 + 2))
        var strongest = 0
        for (x in bounds.x * 2 until (bounds.x + bounds.width) * 2) for (y in bounds.y * 2 until (bounds.y + bounds.height) * 2) {
            strongest = maxOf(strongest, difference(Color(image.getRGB(x, y)), background))
        }
        val code = difference(scheme.defaultForeground, background)
        assertTrue("$name: blame $strongest, code $code", strongest in 60 until code)
    }

    private fun difference(a: Color, b: Color) = (abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue)) / 3

    private fun save(image: BufferedImage, name: String) {
        val folder = Files.createDirectories(Path.of(System.getProperty("user.dir"), "build", "shots"))
        ImageIO.write(image, "png", folder.resolve("blame-$name.png").toFile())
    }
}
