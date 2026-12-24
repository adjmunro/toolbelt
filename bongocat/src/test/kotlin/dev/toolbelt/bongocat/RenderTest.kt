package dev.toolbelt.bongocat

import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.impl.EditorColorsSchemeImpl
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.util.JDOMUtil
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

/** Paints the cat for real, at Retina scale. The pictures go to `bongocat/build/shots` to be looked at. */
class RenderTest : BongoCatTestCase() {
    fun `test every frame in light and dark`() {
        for (theme in listOf("light", "dark")) {
            open(CODE, WIDTH, HEIGHT)
            editor.colorsScheme = loadScheme(theme)
            editor.caretModel.moveToOffset(CODE.indexOf("cache.put") + 5)
            press("a", gap = 5000)
            waitForArt()
            shoot("right-$theme")
            press("b")
            shoot("left-$theme")
            pass(500)
            shoot("middle-$theme")
            pass(500)
            val empty = paint()

            press("a".repeat(20))
            pass(500)
            shoot("bam-shake-$theme")
            pass(700)
            shoot("bam-grow-$theme")
            pass(800)
            assertNull(cat())
            assertTrue("the last picture is gone", differences(empty, paint()) < 5000)
        }
    }

    fun `test placement, size and opacity`() {
        open(CODE, WIDTH, HEIGHT)
        editor.colorsScheme = loadScheme("light")
        editor.caretModel.moveToOffset(5)
        press("a")
        waitForArt()
        shoot("first-line")

        editor.caretModel.moveToOffset(editor.document.text.indexOf("cache.put") + 5)
        editor.scrollingModel.scrollToCaret(ScrollType.MAKE_VISIBLE)
        BongoCatSettings.getInstance().change { it.copy(size = 150, opacity = 40) }
        press("a")
        shoot("large-and-faint")
    }

    /** Takes the picture, and checks that the cat is what makes it differ from the bare editor. */
    private fun shoot(name: String) {
        val cat = cat()!!
        val with = paint()
        cat.isVisible = false
        val without = paint()
        cat.isVisible = true
        val path = Path.of(System.getProperty("user.dir"), "build", "shots", "$name.png")
        Files.createDirectories(path.parent)
        ImageIO.write(with, "png", path.toFile())
        assertTrue("$name shows a cat", differences(with, without) > 500)
    }

    private fun differences(a: BufferedImage, b: BufferedImage): Int =
        (0 until a.width).sumOf { x -> (0 until a.height).count { y -> a.getRGB(x, y) != b.getRGB(x, y) } }

    private fun paint(): BufferedImage {
        val image = BufferedImage(WIDTH * 2, HEIGHT * 2, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.scale(2.0, 2.0)
        g.clipRect(0, 0, WIDTH, HEIGHT)
        editor.contentComponent.paint(g)
        g.dispose()
        return image
    }

    /** The new UI's own scheme, which the test IDE doesn't register. */
    private fun loadScheme(theme: String): EditorColorsScheme {
        val parent = EditorColorsManager.getInstance().getScheme(if (theme == "light") "Default" else "Darcula")
        val xml = EditorImpl::class.java.getResourceAsStream("/themes/expUI/expUI_${theme}Scheme.xml")!!
        return EditorColorsSchemeImpl(parent).apply { readExternal(JDOMUtil.load(xml)) }
    }

    companion object {
        private const val WIDTH = 480
        private const val HEIGHT = 300

        private val CODE = """
            package demo

            class Repository(private val cache: MutableMap<String, Int>) {
                fun load(key: String): Int {
                    val known = cache[key]
                    if (known != null) return known

                    val fresh = key.length
                    cache.put(key, fresh)
                    return fresh
                }
            }
        """.trimIndent()
    }
}
