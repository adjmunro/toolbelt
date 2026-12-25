package nz.adjmunro.toolbelt.expectactual

import com.intellij.ide.impl.HeadlessDataManager
import com.intellij.ide.ui.UITheme
import com.intellij.ide.ui.laf.IntelliJLaf
import com.intellij.ide.ui.laf.UIThemeLookAndFeelInfoImpl
import com.intellij.ide.ui.laf.darcula.DarculaLaf
import com.intellij.openapi.actionSystem.impl.ActionToolbarImpl
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.IconLoader
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.IconManager
import com.intellij.ui.JBColor
import com.intellij.ui.icons.CoreIconManager
import com.intellij.util.ui.UIUtil
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.swing.JComponent
import javax.swing.UIManager

/**
 * Paints the tool window to `expectactual/build/shots`. The assertions only prove that rows and icons are
 * painted. Whether they look good needs eyes. For the pictures run this class alone: the IDE's icons stay
 * blank if another test in the same process has touched them first.
 */
class RenderTest : KmpTestCase() {
    override fun setUp() {
        IconManager.activate(CoreIconManager())
        super.setUp()
        HeadlessDataManager.fallbackToProductionDataManager(testRootDisposable)
    }

    override fun tearDown() {
        try {
            super.tearDown()
        } finally {
            IconManager.deactivate()
        }
    }

    fun `test the tool window in light and dark`() {
        addSample()
        val model = ExpectActualModel(project, testRootDisposable)
        timeoutRunBlocking { model.update() }
        Files.writeString(shots().resolve("sample.md"), MarkdownExport.render(model.state.value.rows.filter { it.isMissing }, model.state.value.rows.size, RowFilter(missingOnly = true)))

        for (dark in listOf(false, true)) withTheme(dark) {
            val name = if (dark) "dark" else "light"
            val panel = ExpectActualPanel(project)
            Disposer.register(testRootDisposable, panel)
            // Without a peer, Swing skips the table header and the insides of the combo box.
            panel.addNotify()
            panel.show(model.state.value)
            val full = paint(panel, 1100, 330)
            save("tool-window-$name", full)
            panel.setFilter(RowFilter(gradleProject = ":shared", missingOnly = true))
            val filtered = paint(panel, 1100, 200)
            save("missing-only-$name", filtered)
            panel.show(ExpectActualState(ExpectActualState.Phase.INDEXING))
            val indexing = paint(panel, 1100, 140)
            save("indexing-$name", indexing)
            save("gutter-icons-$name", icons())

            // Only the rows, as the filters above and the scroll bar beside them differ anyway.
            val strips = listOf(full, filtered, indexing).map { it.getRGB(0, 84, 1800, 150, null, 0, 1800).toList() }
            assertEquals("the pictures differ", 3, strips.toSet().size)
            assertTrue(panel.table.background.rgb in colors(full))
            assertTrue("rows, icons and text are painted", colors(full).size > 50)
        }
    }

    private fun addSample() {
        addFile(
            "shared/commonMain/platform/Platform.kt",
            """
            package platform

            /** The running platform. */
            expect val platformName: String

            expect fun randomUuid(): String
            expect fun String.sha256(salt: ByteArray? = null): String
            expect class Clock() {
                fun now(): Long
                fun monotonic(): Long
            }
            expect class HttpEngine(timeoutMillis: Long)
            """.trimIndent(),
        )
        addFile(
            "shared/iosMain/platform/Platform.ios.kt",
            "package platform\nactual val platformName = \"iOS\"\nactual fun randomUuid() = \"\"\nactual class Clock { actual fun now() = 1L }",
        )
        addFile(
            "shared/jvmMain/platform/Platform.jvm.kt",
            "package platform\nactual val platformName = \"JVM\"\nactual fun randomUuid() = \"\"\nactual fun String.sha256(salt: ByteArray?) = \"\"\nactual class Clock { actual fun now() = 1L\nactual fun monotonic() = 1L }",
        )
        addFile("shared/androidMain/platform/Platform.android.kt", "package platform\nactual val platformName = \"Android\"\nactual class Clock { actual fun now() = 1L\nactual fun monotonic() = 1L }")
        addFile("shared/iosArm64Main/platform/HttpEngine.iosArm64.kt", "package platform\nactual class HttpEngine actual constructor(timeoutMillis: Long)")
        addFile("shared/commonTest/platform/RunTest.kt", "package platform\nexpect fun runBlockingTest(block: suspend () -> Unit)")
        addFile("core/commonMain/log/Logger.kt", "package log\nexpect fun log(tag: String, message: String)\n@OptionalExpectation expect annotation class Keep()")
        addFile("core/jvmCommonMain/log/Logger.jvmCommon.kt", "package log\nactual fun log(tag: String, message: String) {}")
        addFile("core/jsMain/log/Logger.js.kt", "package log\nactual fun log(tag: String, message: String) {}")
    }

    /** The new UI's own themes. The test IDE starts without them. */
    private fun withTheme(dark: Boolean, action: () -> Unit) = runInEdtAndWait {
        val before = UIManager.getLookAndFeel()
        try {
            UIManager.setLookAndFeel(if (dark) DarculaLaf() else IntelliJLaf())
            val resource = "/themes/expUI/expUI_${if (dark) "dark" else "light"}.theme.json"
            val theme = UITheme.loadTempThemeFromJson(UITheme::class.java.getResourceAsStream(resource)!!, "render-$dark")
            UIThemeLookAndFeelInfoImpl(theme).installTheme(UIManager.getLookAndFeelDefaults())
            JBColor.setDark(dark)
            IconLoader.setUseDarkIcons(dark)
            IconLoader.activate()
            action()
        } finally {
            UIManager.setLookAndFeel(before)
            JBColor.setDark(false)
            IconLoader.setUseDarkIcons(false)
            IconLoader.deactivate()
        }
    }

    private fun icons(): BufferedImage {
        val image = BufferedImage(5 * 24 * ZOOM, 24 * ZOOM, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.scale(ZOOM.toDouble(), ZOOM.toDouble())
        g.color = UIUtil.getTableBackground()
        g.fillRect(0, 0, 200, 24)
        listOf(0 to 4, 1 to 4, 2 to 3, 4 to 4, 0 to 0).forEachIndexed { index, (covered, total) ->
            CoverageIcon(covered, total).paintIcon(null, g, 6 + index * 24, 6)
        }
        g.dispose()
        return image
    }

    private fun paint(component: Component, width: Int, height: Int): BufferedImage {
        component.size = Dimension(width, height)
        layOut(component)
        UIUtil.findComponentsOfType(component as JComponent, ActionToolbarImpl::class.java).forEach { toolbar ->
            PlatformTestUtil.waitForFuture(toolbar.updateActionsAsync())
        }
        repeat(2) { layOut(component) }
        val image = BufferedImage(width * SCALE, height * SCALE, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.scale(SCALE.toDouble(), SCALE.toDouble())
        component.paint(g)
        g.dispose()
        return image
    }

    /** Nothing here has a window, so nobody else asks for a layout. */
    private fun layOut(component: Component) {
        component.doLayout()
        if (component is Container) component.components.forEach(::layOut)
    }

    private fun colors(image: BufferedImage): Set<Int> =
        (0 until image.width).flatMapTo(HashSet()) { x -> (0 until image.height).map { y -> image.getRGB(x, y) } }

    private fun save(name: String, image: BufferedImage) {
        ImageIO.write(image, "png", shots().resolve("$name.png").toFile())
    }

    private fun shots(): Path = Files.createDirectories(Path.of("build/shots"))

    private companion object {
        const val SCALE = 2
        const val ZOOM = 6
    }
}
