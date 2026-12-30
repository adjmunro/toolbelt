package nz.adjmunro.toolbelt.projectpaths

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
            tester.typeWithPauses(typed)
            runInEdtAndWait { offered = fixture.lookupElementStrings.orEmpty() }
        }
        return offered
    }

    fun `test typing in a Kotlin project path opens the list`() {
        assertContainsElements(typeInto("app/build.gradle.kts", """project(":<caret>")""", "co"), ":core")
    }

    fun `test typing in a Groovy project path opens the list`() {
        assertContainsElements(typeInto("core/build.gradle", """project(':<caret>')""", "ap"), ":app")
    }
}
