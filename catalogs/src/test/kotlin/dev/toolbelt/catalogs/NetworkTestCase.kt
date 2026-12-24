package dev.toolbelt.catalogs

import com.intellij.openapi.components.service
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import org.jetbrains.plugins.gradle.settings.GradleSettings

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
            folder = FileUtil.createTempDirectory("metadata", null).toPath()
            clock = { now }
            forget()
        }
        VersionLookup.getInstance(project).reset()
    }

    override fun tearDown() {
        try {
            GradleSettings.getInstance(project).isOfflineWork = false
            PublicRepositories.central = PublicRepositories.CENTRAL_URL
            PublicRepositories.google = PublicRepositories.GOOGLE_URL
            PublicRepositories.pluginPortal = PublicRepositories.PLUGIN_PORTAL_URL
            service<MavenClient>().apply { clock = System::currentTimeMillis; forget() }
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
