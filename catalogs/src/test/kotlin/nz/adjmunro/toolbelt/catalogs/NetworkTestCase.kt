package nz.adjmunro.toolbelt.catalogs

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.components.service
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import org.jetbrains.plugins.gradle.settings.GradleSettings
import java.time.Duration

/** Points the public repositories at a [MavenServer], with an empty cache. */
abstract class NetworkTestCase : CatalogTestCase() {
    protected lateinit var server: MavenServer
    private var now = 1_800_000_000_000L

    override fun setUp() {
        super.setUp()
        server = MavenServer()
        PublicRepositories.central = server.url("central")
        PublicRepositories.google = server.url("google")
        PublicRepositories.pluginPortal = server.url("portal")
        MavenClient.getInstance().apply {
            folder = FileUtil.createTempDirectory("metadata", null).toPath().resolve("current")
            clock = { now }
            forget()
        }
        VersionLookup.getInstance(project).reset()
        declare("google(); mavenCentral()")
    }

    /** Declares repositories the way most projects do, where build scripts can't add their own. */
    protected fun declare(repositories: String) = settingsScript(
        """
        dependencyResolutionManagement {
            repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
            repositories { $repositories }
        }
        """,
    )

    protected fun settingsScript(text: String) {
        val file = myFixture.tempDirFixture.findOrCreateDir(".").findChild("settings.gradle.kts")
        if (file == null) myFixture.tempDirFixture.createFile("settings.gradle.kts", text)
        else runWriteAction { VfsUtil.saveText(file, text) }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
    }

    override fun tearDown() {
        try {
            GradleSettings.getInstance(project).isOfflineWork = false
            TrustedProjects.setProjectTrusted(project, true)
            PublicRepositories.central = PublicRepositories.CENTRAL_URL
            PublicRepositories.google = PublicRepositories.GOOGLE_URL
            PublicRepositories.pluginPortal = PublicRepositories.PLUGIN_PORTAL_URL
            service<MavenClient>().apply { clock = System::currentTimeMillis; deadline = Duration.ofSeconds(20); forget() }
            VersionLookup.getInstance(project).reset()
            server.close()
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    protected fun hoursPass(hours: Long) {
        now += hours * 3_600_000
        reopen()
    }

    /** As if the IDE restarted: only the disk cache is left. */
    protected fun restart() {
        MavenClient.getInstance().forget()
        VersionLookup.getInstance(project).reset()
        reopen()
    }

    /** The IDE doesn't highlight an unchanged file again by itself. */
    private fun reopen() = refreshOpenEditors(project)

    /** Highlights the open catalogue, lets the lookup it starts finish, and highlights again. */
    protected fun lookUp() {
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        // The lookup may end during this first pass and restart it, which plain doHighlighting() forbids.
        CodeInsightTestFixtureImpl.instantiateAndRun(myFixture.file, myFixture.editor, intArrayOf(), true)
        PlatformTestUtil.waitWithEventsDispatching("The lookup never ended", { !VersionLookup.getInstance(project).isBusy }, 30)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        myFixture.doHighlighting()
    }
}
