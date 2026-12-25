package nz.adjmunro.toolbelt.catalogs

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.impl.EditorColorsSchemeImpl
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.util.JDOMUtil
import java.awt.Dimension
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

/**
 * Paints real editors to `catalogs/build/shots`, so the look can be checked without opening an IDE. The
 * assertions prove that the right hints were there to paint. Whether they look good needs eyes.
 */
class RenderTest : NetworkTestCase() {
    private val catalog = """
        [versions]
        agp = "9.3.0"
        compose-bom = "2026.05.00"
        kotlin = "2.4.0"
        okhttp = "5.1.0"

        [libraries]
        compose-bom = { module = "androidx.compose:compose-bom", version.ref = "compose-bom" }
        compose-ui = { module = "androidx.compose.ui:ui" }
        okhttp = { module = "com.squareup.okhttp3:okhttp", version.ref = "okhttp" }
        okhttp-logging-interceptor = { module = "com.squareup.okhttp3:logging-interceptor", version.ref = "okhttp" }
        okio = "com.squareup.okio:okio:3.9.0"

        [plugins]
        android-application = { id = "com.android.application", version.ref = "agp" }
        kotlin-android = { id = "org.jetbrains.kotlin.android", version.ref = "kotlin" }

        [bundles]
        network = ["okhttp", "okhttp-logging-interceptor", "okio"]
        """

    private val kotlinScript = """
        plugins {
            alias(libs.plugins.android.application)
            alias(libs.plugins.kotlin.android)
        }

        dependencies {
            implementation(platform(libs.compose.bom))
            implementation(libs.compose.ui)
            implementation(libs.bundles.network) { isTransitive = false }
            testImplementation(libs.okhttp.logging.interceptor)
            constraints { implementation(libs.okio) }
        }

        println("Kotlin ${'$'}{libs.versions.kotlin.get()}")
        """

    private val groovyScript = """
        plugins {
            alias libs.plugins.android.application
        }

        dependencies {
            implementation platform(libs.compose.bom)
            implementation libs.bundles.network
            testImplementation libs.okhttp.logging.interceptor
        }
        """

    fun `test Kotlin script`() {
        catalog(catalog)
        openScript(kotlinScript)
        shoot(
            "build-gradle-kts",
            "com.android.application:9.3.0", "org.jetbrains.kotlin.android:2.4.0",
            "androidx.compose:compose-bom:2026.05.00", "androidx.compose.ui:ui", "3 libraries",
            "com.squareup.okhttp3:logging-interceptor:5.1.0", "com.squareup.okio:okio:3.9.0", "2.4.0",
        )
    }

    fun `test Groovy script`() {
        catalog(catalog)
        openScript(groovyScript, "app/build.gradle")
        shoot(
            "build-gradle",
            "com.android.application:9.3.0", "androidx.compose:compose-bom:2026.05.00", "3 libraries",
            "com.squareup.okhttp3:logging-interceptor:5.1.0",
        )
    }

    fun `test catalogue`() {
        server.publish("central", "com.squareup.okhttp3:okhttp", "5.1.0", "5.3.2")
        server.publish("central", "com.squareup.okhttp3:logging-interceptor", "5.1.0", "5.3.2")
        server.publish("central", "com.squareup.okio:okio", "3.9.0", "3.16.4")
        openCatalog(catalog)
        FakeSync.run(
            project, myFixture.file.virtualFile.parent.parent.path,
            mapOf(":app" to listOf("androidx.compose.ui:ui:1.11.2", "com.squareup.okio:okio:3.16.0", "com.squareup.okhttp3:okhttp:5.1.0")),
        )
        lookUp()
        assertSameElements(
            myFixture.findAllGutters().mapNotNull { it.tooltipText }.filter { it.startsWith("Version ") },
            "Version 5.3.2 is available, 5.1.0 is declared", "Version 3.16.4 is available, 3.9.0 is declared",
        )
        shoot("libs-versions-toml", "resolved 1.11.2", "resolved 3.16.0")
    }

    private fun shoot(name: String, vararg hints: String) {
        assertEquals(hints.toList(), hints().sortedBy { it.offset }.map { it.text })
        val editor = myFixture.editor as EditorImpl
        val width = 900
        editor.settings.isLineNumbersShown = true
        editor.scrollPane.size = Dimension(width, 2000)
        editor.scrollPane.viewport.extentSize = Dimension(width, 2000)
        editor.contentComponent.size = Dimension(width, 2000)
        for (theme in listOf("light", "dark")) {
            val scheme = loadScheme(theme)
            editor.colorsScheme = scheme
            ApplicationManager.getApplication().messageBus.syncPublisher(EditorColorsManager.TOPIC).globalSchemeChange(scheme)
            val image = paint(editor, width)
            val path = Path.of(System.getProperty("user.dir"), "build", "shots", "$name-$theme.png")
            Files.createDirectories(path.parent)
            ImageIO.write(image, "png", path.toFile())
        }
    }

    /** The new UI's own scheme, which the test IDE knows nothing of. It only registers the two base schemes. */
    private fun loadScheme(theme: String): EditorColorsScheme {
        val parent = EditorColorsManager.getInstance().getScheme(if (theme == "light") "Default" else "Darcula")
        val xml = EditorImpl::class.java.getResourceAsStream("/themes/expUI/expUI_${theme}Scheme.xml")!!
        return EditorColorsSchemeImpl(parent).apply { readExternal(JDOMUtil.load(xml)) }
    }

    private fun paint(editor: EditorImpl, width: Int): BufferedImage {
        val height = editor.visualLineToYRange(editor.offsetToVisualLine(editor.document.textLength, false))[1] + 10
        val gutter = editor.gutterComponentEx
        gutter.size = Dimension(gutter.preferredSize.width, 2000)
        val image = BufferedImage((gutter.width + width) * SCALE, height * SCALE, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.scale(SCALE.toDouble(), SCALE.toDouble())
        g.clipRect(0, 0, gutter.width + width, height)
        gutter.paint(g)
        g.translate(gutter.width, 0)
        g.clipRect(0, 0, width, height)
        editor.contentComponent.paint(g)
        g.dispose()
        return image
    }

    private companion object {
        const val SCALE = 2
    }
}
