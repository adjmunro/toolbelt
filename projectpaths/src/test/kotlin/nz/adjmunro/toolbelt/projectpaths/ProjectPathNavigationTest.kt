package nz.adjmunro.toolbelt.projectpaths

import com.intellij.codeInsight.navigation.actions.GotoDeclarationAction
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileSystemItem
import nz.adjmunro.toolbelt.core.ToolbeltSettings

class ProjectPathNavigationTest : GradleProjectTestCase() {
    /** Where Cmd-click goes from the caret, relative to the project root. Directories end in `/`. */
    private fun targets(): List<String> {
        val found = GotoDeclarationAction.findAllTargetElements(project, fixture.editor, fixture.caretOffset)
        return found.filterIsInstance<PsiFileSystemItem>().map { relative(it) }
    }

    private fun relative(item: PsiFileSystemItem): String =
        item.virtualFile.path.removePrefix(rootPath).removePrefix("/") + if (item is PsiDirectory) "/" else ""

    private fun target(script: String, call: String): String? {
        open(script, call)
        return targets().singleOrNull()
    }

    fun `test Cmd-click opens the module's build file`() {
        open("app/build.gradle.kts", """dependencies { implementation(project(":feature:lo<caret>gin")) }""")

        fixture.performEditorAction(IdeActions.ACTION_GOTO_DECLARATION)

        val opened = FileEditorManager.getInstance(project).selectedTextEditor!!.virtualFile!!
        assertEquals("$rootPath/feature/login/build.gradle.kts", opened.path)
    }

    fun `test each kind of build file and a module without one`() {
        write("feature/marker.txt")

        assertEquals("core/build.gradle", target("app/build.gradle.kts", """project(":co<caret>re")"""))
        assertEquals("app/build.gradle.kts", target("core/build.gradle", """project(':a<caret>pp')"""))
        assertEquals("feature/", target("app/build.gradle.kts", """project(":feat<caret>ure")"""))
        assertEquals("build.gradle.kts", target("app/build.gradle.kts", """project(":<caret>")"""))
        assertEquals(
            "feature/login/build.gradle.kts",
            target("feature/build.gradle.kts", """project("lo<caret>gin")"""),
        )
    }

    fun `test a custom build file name from the settings script`() {
        write("named/names.gradle.kts")
        write("named/build.gradle.kts")
        write("conventional/conventional.gradle.kts")
        open(
            "settings.gradle.kts",
            """
            include(":named", ":conventional")
            project(":named").buildFileName = "names.gradle.kts"
            """,
        )

        assertEquals("named/names.gradle.kts", target("app/build.gradle.kts", """project(":na<caret>med")"""))
        assertEquals(
            "conventional/conventional.gradle.kts",
            target("app/build.gradle.kts", """project(":conven<caret>tional")"""),
        )
    }

    fun `test Gradle takes the Groovy script if there are both`() {
        write("app/build.gradle")
        assertEquals("app/build.gradle", target("core/build.gradle", """project(':a<caret>pp')"""))

        write("groovy/build.gradle")
        write("settings.gradle", "include ':groovy'")
        assertEquals("groovy/build.gradle", target("core/build.gradle", """project(':gro<caret>ovy')"""))
        assertNull(target("core/build.gradle", """project(':fea<caret>ture:login')"""))
    }

    fun `test a synced directory wins over the path`() {
        write("libraries/util/build.gradle.kts")
        sync(*DEFAULT_MODULES, SyncedModule(":util", "libraries/util"))

        assertEquals("libraries/util/build.gradle.kts", target("app/build.gradle.kts", """project(":ut<caret>il")"""))
    }

    fun `test include opens the module it names`() {
        open("settings.gradle.kts", """include(":app", ":co<caret>re")""")

        assertEquals(listOf("core/build.gradle"), targets())
    }

    fun `test an included build and a convention plugin go to their own projects`() {
        sync()

        assertEquals(
            "build-logic/convention/build.gradle.kts",
            target("build-logic/convention/build.gradle.kts", """project(":conv<caret>ention")"""),
        )
        assertEquals(
            "core/build.gradle",
            target("build-logic/convention/src/main/kotlin/android.gradle.kts", """project(":co<caret>re")"""),
        )
    }

    fun `test unknown paths go nowhere`() {
        assertNull(target("app/build.gradle.kts", """project(":no<caret>pe")"""))
    }

    private fun gutters(): List<String> = fixture.findAllGutters()
        .mapNotNull { it.tooltipText }
        .filter { it.startsWith("Open the ") }

    fun `test a gutter icon for each path that leads somewhere`() {
        write("feature/marker.txt")
        open(
            "app/build.gradle.kts",
            """
            project(":core")
            project(":feature")
            project(":nope")
            """,
        )

        assertEquals(listOf("Open the build file of :core", "Open the directory of :feature"), gutters())
    }

    fun `test gutter icons in Groovy and settings scripts`() {
        open("core/build.gradle", """implementation project(':app')""")
        assertEquals(listOf("Open the build file of :app"), gutters())

        open("settings.gradle.kts", "include(\":app\")\ninclude(\":core\")")
        assertEquals(listOf("Open the build file of :app", "Open the build file of :core"), gutters())
    }

    fun `test switching the feature off removes navigation and icons, and on restores them`() {
        open("app/build.gradle.kts", """project(":co<caret>re")""")

        ToolbeltSettings.getInstance().setEnabled(ProjectPathsFeature.id, false)
        assertDoesntContain(targets(), "core/build.gradle")
        assertEmpty(gutters())

        ToolbeltSettings.getInstance().setEnabled(ProjectPathsFeature.id, true)
        assertEquals(listOf("core/build.gradle"), targets())
        assertEquals(1, gutters().size)
    }

    fun `test a module's own name and a renamed root build file`() {
        write("legacy/legacy.gradle")
        write("root.gradle.kts")
        open("settings.gradle.kts", "include(\":legacy\")\nrootProject.buildFileName = \"root.gradle.kts\"")

        assertEquals("legacy/legacy.gradle", target("app/build.gradle.kts", """project(":lega<caret>cy")"""))
        assertEquals("root.gradle.kts", target("app/build.gradle.kts", """project(":<caret>")"""))
    }

    fun `test a convention plugin goes to the main build before a sync`() {
        assertEquals(
            "core/build.gradle",
            target("build-logic/convention/src/main/kotlin/android.gradle.kts", """project(":co<caret>re")"""),
        )
    }

    fun `test include in a settings plugin opens the module`() {
        assertEquals(
            "app/build.gradle.kts",
            target("build-logic/convention/src/main/kotlin/x.settings.gradle.kts", """include(":a<caret>pp")"""),
        )
    }
}
