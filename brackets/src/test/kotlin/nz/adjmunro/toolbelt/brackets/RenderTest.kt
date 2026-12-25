package nz.adjmunro.toolbelt.brackets

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.impl.EditorColorsSchemeImpl
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.util.JDOMUtil
import java.awt.Dimension
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

/**
 * Screenshots, not behaviour tests. They go to `brackets/build/shots`, so the look can be checked without
 * opening an IDE. The one assertion is that the picture isn't blank. Fading, wrapping, folding and tabs are
 * tested in RestrainedModeTest and GuidesTest.
 */
class RenderTest : BracketsTestCase() {
    fun `test screenshot of Kotlin`() = shoot("kotlin", "a.kt", KOTLIN)

    fun `test screenshot of Kotlin in restrained mode`() {
        change { copy(restrained = true) }
        shoot("kotlin-restrained", "a.kt", KOTLIN)
    }

    fun `test screenshot of Kotlin wrapped, folded and with tabs`() = shoot("kotlin-wrap-fold-tabs", "a.kt", WRAPPED, width = 420) { editor ->
        editor.settings.isUseSoftWraps = true
        val text = editor.document.text
        editor.foldingModel.runBatchFoldingOperation {
            val start = text.indexOf("{ // folded")
            val end = text.indexOf("} // end") + 1
            val region = editor.foldingModel.allFoldRegions.find { it.startOffset == start }
                ?: editor.foldingModel.addFoldRegion(start, end, "{...}")!!
            region.isExpanded = false
        }
    }

    fun `test screenshot of XML`() = shoot("xml", "a.xml", XML)

    fun `test screenshot of YAML`() = shoot("yaml", "a.yaml", YAML)

    private fun shoot(name: String, file: String, text: String, width: Int = 760, prepare: (EditorEx) -> Unit = {}) {
        open(file, text)
        val editor = myFixture.editor as EditorImpl
        editor.scrollPane.viewport.extentSize = Dimension(width, 2000)
        editor.contentComponent.size = Dimension(width, 2000)
        prepare(editor)
        for (theme in listOf("light", "dark")) {
            val scheme = loadScheme(theme)
            editor.colorsScheme = scheme
            ApplicationManager.getApplication().messageBus.syncPublisher(EditorColorsManager.TOPIC).globalSchemeChange(scheme)
            val image = paint(editor, width)
            val path = Path.of(System.getProperty("user.dir"), "build", "shots", "$name-$theme.png")
            Files.createDirectories(path.parent)
            ImageIO.write(image, "png", path.toFile())

            val colours = (0 until image.width).flatMap { x -> (0 until image.height).map { y -> image.getRGB(x, y) } }.toSet()
            assertTrue("$name-$theme shows depth 1", BracketColors.color(scheme, 0).rgb in colours)
        }
    }

    /** The new UI's own scheme, which the test IDE knows nothing of. It only registers the two base schemes. */
    private fun loadScheme(theme: String): EditorColorsScheme {
        val parent = EditorColorsManager.getInstance().getScheme(if (theme == "light") "Default" else "Darcula")
        val xml = EditorImpl::class.java.getResourceAsStream("/themes/expUI/expUI_${theme}Scheme.xml")!!
        return EditorColorsSchemeImpl(parent).apply { readExternal(JDOMUtil.load(xml)) }
    }

    private fun paint(editor: EditorImpl, width: Int): BufferedImage {
        val component = editor.contentComponent
        val height = editor.visualLineToYRange(editor.offsetToVisualLine(editor.document.textLength, false))[1] + 10
        val image = BufferedImage(width * SCALE, height * SCALE, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.scale(SCALE.toDouble(), SCALE.toDouble())
        g.clipRect(0, 0, width, height)
        component.paint(g)
        g.dispose()
        return image
    }

    companion object {
        private const val SCALE = 2

        private val KOTLIN = """
            package demo

            class Repository<T : Any>(private val cache: MutableMap<String, List<T>>) {
                /** Loads [T] for a (possibly stale) key. */
                fun load(key: String, fallback: () -> List<T>): List<T> {
                    val rows = cache[key] ?: run {
                        val fresh = fallback().filter { row -> row.toString().isNotEmpty() }

                        cache.put(key, fresh)
                        fresh.also { println("loaded ${'$'}{fresh.map { it.hashCode() }} (${'$'}key)") }
                    }<caret>
                    return rows.sortedWith(compareBy({ it.hashCode() }, { it.toString() }))
                }

                private val query = ""${'"'}
                    select (a, b)
                  from [table]
                where x = {y}
                ""${'"'}.trimIndent()

                fun update(
                    key: String,
                    value: List<T>,
                ) {
                    if (value.size < 2 && key > "a") {
                        cache[key] = value
                    } else {
                        listOf(1, 2).forEach {
                            cache.getOrPut(key) { emptyList() }
                        }
                    }
                }
            }

            fun top() {
                println(listOf(listOf(arrayOf(1)[0])))
            }
        """.trimIndent().replace("    }<caret>", "    }").replace("fresh.also", "fr<caret>esh.also")

        private val WRAPPED = """
            class A {
                fun wrapped() {
                    println("a long line that has to wrap somewhere because the editor is narrow", listOf(1, 2, 3))
                    val x = 1<caret>
                }

                fun folded() { // folded
                    println("hidden")
                } // end

            	fun tabs() {
            		run {
            			println("tabs")

            			println("tabs")
            		}
            	}
            }
        """.trimIndent()

        private val XML = """
            <?xml version="1.0" encoding="utf-8"?>
            <LinearLayout
                xmlns:android="http://schemas.android.com/apk/res/android"
                android:layout_width="match_parent">
                <FrameLayout>
                    <TextView
                        android:text="(hello)"<caret>
                        android:textSize="12sp" />

                    <Button android:text="[ok]" />
                </FrameLayout>
            </LinearLayout>
        """.trimIndent()

        private val YAML = """
            on: { push: { branches: [main, "release/[0-9]"] } }
            jobs:
              build:
                runs-on: ubuntu
                steps:
                  - uses: actions/checkout
                    with:
                      depth: 0<caret>

                  - run: ./gradlew check
              deploy:
                needs: [build]
        """.trimIndent()
    }
}
