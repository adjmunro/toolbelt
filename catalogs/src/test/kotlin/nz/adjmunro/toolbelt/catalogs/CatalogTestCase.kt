package nz.adjmunro.toolbelt.catalogs

import com.intellij.codeInsight.hints.declarative.InlayActionData
import com.intellij.codeInsight.hints.declarative.impl.inlayRenderer.DeclarativeInlayRendererBase
import com.intellij.codeInsight.hints.declarative.impl.views.TextInlayPresentationEntry
import com.intellij.codeInsight.daemon.ProblemHighlightFilter
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import nz.adjmunro.toolbelt.core.testing.settleProjectSystem

/**
 * The developer's own Gradle cache, init scripts and local repository, which no test may look at. They stay hidden after a
 * test, as highlighting can go on while it is torn down.
 */
internal object OwnCaches {
    fun hide() {
        LocalArtifacts.getInstance().forget()
        GradleHome.folder = FileUtil.createTempDirectory("gradle-home", null).toPath()
        LocalMaven.home = FileUtil.createTempDirectory("m2", null).toPath()
    }
}

/** A light project with a `gradle/libs.versions.toml`. */
abstract class CatalogTestCase : BasePlatformTestCase() {
    protected val settings: CatalogsSettings get() = CatalogsSettings.getInstance()

    override fun setUp() {
        super.setUp()
        settleProjectSystem(project)
        // Kotlin refuses to highlight a build script outside a real Gradle project.
        ExtensionTestUtil.maskExtensions(ProblemHighlightFilter.EP_NAME, emptyList(), testRootDisposable)
        OwnCaches.hide()
    }

    override fun tearDown() {
        try {
            settings.loadState(CatalogsSettings.Data())
            ToolbeltSettings.getInstance().loadState(ToolbeltSettings.Data())
            FakeSync.clear(project)
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    protected fun catalog(text: String) = myFixture.addFileToProject("gradle/libs.versions.toml", text.trimIndent())

    protected fun openCatalog(text: String) {
        myFixture.configureFromExistingVirtualFile(catalog(text).virtualFile)
    }

    protected fun openScript(text: String, name: String = "app/build.gradle.kts") {
        myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject(name, text.trimIndent()).virtualFile)
    }

    /** Asks an action whether it applies here without running it. */
    protected fun isOffered(id: String): Boolean =
        myFixture.testAction(Probe(ActionManager.getInstance().getAction(id))).isEnabledAndVisible

    private class Probe(private val action: AnAction) : AnAction() {
        override fun getActionUpdateThread() = action.actionUpdateThread
        override fun update(e: AnActionEvent) = action.update(e)
        override fun actionPerformed(e: AnActionEvent) = Unit
    }

    protected data class Hint(val offset: Int, val text: String, val tooltip: String?, val action: InlayActionData?)

    /** Runs the IDE's own highlighting and returns every declarative hint it put in the editor. */
    protected fun hints(): List<Hint> {
        myFixture.doHighlighting()
        val model = myFixture.editor.inlayModel
        val end = myFixture.editor.document.textLength
        val inlays: List<Inlay<*>> = model.getInlineElementsInRange(0, end) + model.getAfterLineEndElementsInRange(0, end)
        return inlays.mapNotNull { inlay ->
            val list = (inlay.renderer as? DeclarativeInlayRendererBase<*>)?.presentationLists?.single() ?: return@mapNotNull null
            val entries = list.getEntries()
            Hint(
                inlay.offset,
                entries.joinToString("") { (it as TextInlayPresentationEntry).text },
                list.model.tooltip,
                entries.firstNotNullOfOrNull { it.clickArea?.actionData },
            )
        }
    }
}
