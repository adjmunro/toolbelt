package nz.adjmunro.toolbelt.catalogs

import com.intellij.codeInsight.navigation.actions.GotoDeclarationAction
import com.intellij.ide.browsers.BrowserLauncher
import com.intellij.ide.browsers.WebBrowser
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.pom.Navigatable
import com.intellij.testFramework.replaceService
import com.intellij.util.ui.UIUtil
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Path

class WebPagesTest : NetworkTestCase() {
    private val opened = mutableListOf<String>()

    override fun setUp() {
        super.setUp()
        val browser = object : BrowserLauncher() {
            override fun open(url: String) { opened += url }
            override fun browse(file: File) = Unit
            override fun browse(file: Path) = Unit
            override fun browse(url: String, browser: WebBrowser?, project: Project?) { opened += url }
        }
        ApplicationManager.getApplication().replaceService(BrowserLauncher::class.java, browser, testRootDisposable)
    }

    /** What Cmd-click at the caret would go to. */
    private fun targets(text: String) = myFixture.run {
        configureByText("libs.versions.toml", text)
        GotoDeclarationAction.findAllTargetElements(project, editor, caretOffset).toList()
    }

    private fun follow(text: String): String {
        (targets(text).single() as Navigatable).navigate(true)
        UIUtil.dispatchAllInvocationEvents()
        return opened.removeLast()
    }

    fun `test a library opens its page`() {
        val central = "https://central.sonatype.com/artifact/com.squareup.okio/okio"
        assertEquals(central, follow("[libraries]\na = { module = \"com.squareup.<caret>okio:okio\", version = \"3.9.0\" }"))
        assertEquals(central, follow("[libraries]\na = \"com.squareup.okio:ok<caret>io:3.9.0\""))
        assertEquals(central, follow("[libraries]\na = { group = \"com.squareup.okio\", name = \"ok<caret>io\" }"))
        assertEquals(
            "https://maven.google.com/web/index.html#androidx.core:core-ktx",
            follow("[libraries]\na = \"androidx.core:core<caret>-ktx:1.13.0\""),
        )
        settings.change { it.copy(browserTarget = BrowserTarget.MVN_REPOSITORY) }
        assertEquals(
            "https://mvnrepository.com/artifact/androidx.core/core-ktx",
            follow("[libraries]\na = \"androidx.core:core<caret>-ktx:1.13.0\""),
        )
    }

    fun `test the IDE's own navigation is untouched`() {
        val catalog = "[versions]\nokio = \"3.9.0\"\n[libraries]\nok = { module = \"a:b\", version.ref = \"okio\" }\n[bundles]\nall = [\"ok\"]"
        val version = targets(catalog.replace("ref = \"okio\"", "ref = \"ok<caret>io\"")).single()
        assertEquals("okio = \"3.9.0\"", version.text)
        val library = targets(catalog.replace("[\"ok\"]", "[\"o<caret>k\"]")).single()
        assertTrue("$library", library !is LibraryPage)
        assertTrue(targets(catalog.replace("\"3.9.0\"", "\"3.<caret>9.0\"")).none { it is LibraryPage })
    }

    fun `test nothing to follow when off`() {
        val text = "[libraries]\na = \"a:<caret>b:1\""
        settings.change { it.copy(webLinks = false) }
        assertEmpty(targets(text))
        settings.change { it.copy(webLinks = true) }
        assertSize(1, targets(text))
        ToolbeltSettings.getInstance().setEnabled("catalogs", false)
        assertEmpty(targets(text))
        ToolbeltSettings.getInstance().setEnabled("catalogs", true)
        assertSize(1, targets(text))
    }

    private fun notes(coordinate: String, version: String = "1.0"): String = runBlocking {
        val (group, name) = coordinate.split(":")
        ReleaseNotes.getInstance(project).find(ReleaseNotesTarget(Coordinate(group, name), version, server.url("central"), "fallback"))
    }

    fun `test known release notes need no request`() {
        val expected = mapOf(
            "androidx.core:core-ktx" to "https://developer.android.com/jetpack/androidx/releases/core#1.0",
            "androidx.compose.material3:material3" to "https://developer.android.com/jetpack/androidx/releases/compose-material3#1.0",
            "androidx.test.espresso:espresso-core" to "https://developer.android.com/jetpack/androidx/releases/test#1.0",
            "androidx.unheard.of:x" to "https://developer.android.com/jetpack/androidx/versions",
            "androidx.compose:compose-bom" to "https://developer.android.com/develop/ui/compose/bom/bom-mapping",
            "com.android.application:com.android.application.gradle.plugin" to "https://developer.android.com/build/releases/gradle-plugin",
        )
        for ((coordinate, page) in expected) assertEquals(coordinate, page, notes(coordinate))
        assertEmpty(server.paths)
    }

    fun `test release notes from the POM`() {
        server.pom("central", "a:github:1.0", "<url>https://a.example</url><scm><connection>scm:git:git@github.com:owner/repo.name.git</connection></scm>")
        server.pom("central", "a:site:1.0", "<url>https://a.example/</url>")
        server.pom("central", "a:child:1.0", "<parent><groupId>a</groupId><artifactId>github</artifactId><version>1.0</version></parent>")
        server.pom("central", "a:odd:1.0", "<url>javascript:alert(1)</url>")
        server.pom(
            "central", "p.id:p.id.gradle.plugin:1.0",
            "<dependencies><dependency><groupId>a</groupId><artifactId>github</artifactId><version>1.0</version></dependency></dependencies>",
        )
        assertEquals("https://github.com/owner/repo.name/releases", notes("a:github"))
        assertEquals("https://a.example/", notes("a:site"))
        assertEquals("https://github.com/owner/repo.name/releases", notes("a:child"))
        assertEquals("https://github.com/owner/repo.name/releases", notes("p.id:p.id.gradle.plugin"))
        assertEquals("fallback", notes("a:odd"))
        assertEquals("fallback", notes("a:missing"))
    }

    fun `test release notes read no POM with the network off`() {
        settings.change { it.copy(network = false) }
        assertEquals("fallback", notes("a:github"))
        assertEmpty(server.paths)
    }
}
