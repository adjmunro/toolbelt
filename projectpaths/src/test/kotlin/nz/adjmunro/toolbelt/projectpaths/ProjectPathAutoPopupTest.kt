package nz.adjmunro.toolbelt.projectpaths

import com.android.tools.idea.projectsystem.ProjectSystemService
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.CompletionAutoPopupTester
import com.intellij.testFramework.runInEdtAndWait

/** The list should open while typing, which the IDE doesn't do inside a string unless told to. */
class ProjectPathAutoPopupTest : GradleProjectTestCase() {
    private lateinit var tester: CompletionAutoPopupTester

    override fun setUp() {
        super.setUp()
        tester = CompletionAutoPopupTester(fixture)
    }

    override fun runInDispatchThread() = false

    private fun typeInto(path: String, content: String, typed: String): List<String> {
        var offered = emptyList<String>()
        tester.runWithAutoPopupEnabled {
            runInEdtAndWait { open(path, content) }
            waitUntilNothingIsIndexed()
            tester.typeWithPauses(typed)
            runInEdtAndWait { offered = fixture.lookupElementStrings.orEmpty() }
        }
        return offered
    }

    /**
     * The IDE drops a list that is about to open when indexing starts or ends. Android Studio may still owe the project
     * a change of its roots, which indexes it again. It sends that when someone next asks for the project system.
     */
    private fun waitUntilNothingIsIndexed() {
        runInEdtAndWait {
            ProjectSystemService.getInstance(project).projectSystem
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    fun `test typing in a Kotlin project path opens the list`() {
        assertContainsElements(typeInto("app/build.gradle.kts", """project(":<caret>")""", "co"), ":core")
    }

    fun `test typing in a Groovy project path opens the list`() {
        assertContainsElements(typeInto("core/build.gradle", """project(':<caret>')""", "ap"), ":app")
    }
}
