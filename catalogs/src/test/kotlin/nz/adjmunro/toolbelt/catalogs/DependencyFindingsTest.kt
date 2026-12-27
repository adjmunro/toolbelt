package nz.adjmunro.toolbelt.catalogs

import com.intellij.build.events.impl.FailureResultImpl
import com.intellij.build.events.impl.FinishEventImpl
import com.intellij.build.events.impl.SuccessResultImpl
import com.intellij.codeInsight.daemon.ProblemHighlightFilter
import com.intellij.codeInsight.hint.HintManager
import com.intellij.codeInsight.hint.HintManagerImpl
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.externalSystem.model.execution.ExternalSystemTaskExecutionSettings
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.internal.InternalExternalProjectInfo
import com.intellij.openapi.externalSystem.model.project.ModuleData
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemBuildEvent
import com.intellij.openapi.externalSystem.service.project.manage.ProjectDataManagerImpl
import com.intellij.openapi.externalSystem.ExternalSystemModulePropertyManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.replaceService
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import nz.adjmunro.toolbelt.gradlemodel.testing.LinkedGradleTestCase
import org.jetbrains.plugins.gradle.model.DefaultExternalProject
import org.jetbrains.plugins.gradle.model.DefaultGradleExtension
import org.jetbrains.plugins.gradle.model.DefaultGradleExtensions
import org.jetbrains.plugins.gradle.model.GradleExtensions
import org.jetbrains.plugins.gradle.service.project.data.ExternalProjectDataCache
import org.jetbrains.plugins.gradle.settings.GradleExtensionsSettings
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.jetbrains.plugins.gradle.util.gradlePath
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime

private const val CHECK = "nz.adjmunro.toolbelt.catalogs.checkDependencies"

class DependencyFindingsTest : LinkedGradleTestCase() {
    private val settings: CatalogsSettings get() = CatalogsSettings.getInstance()

    override fun setUp() {
        super.setUp()
        OwnCaches.hide()
        // Kotlin refuses to highlight a build script outside a real Gradle project.
        ExtensionTestUtil.maskExtensions(ProblemHighlightFilter.EP_NAME, emptyList(), testRootDisposable)
        fixture.enableInspections(DependencyFindingsInspection())
        write("settings.gradle.kts", """
            rootProject.name = "marina"
            include(":app", ":core:tide", ":core:charts", ":tools")
            """)
        write("gradle/libs.versions.toml", """
            [libraries]
            okio = "com.squareup.okio:okio:3.9.0"
            gson = "com.google.code.gson:gson:2.11.0"
            slf4j-api = "org.slf4j:slf4j-api:2.0.13"
            lang = "org.apache.commons:commons-lang3:3.17.0"
            [bundles]
            text = ["gson", "lang"]
            """)
        for (module in listOf("core/tide", "core/charts", "tools")) write("$module/build.gradle.kts")
    }

    override fun tearDown() {
        try {
            settings.loadState(CatalogsSettings.Data())
            ToolbeltSettings.getInstance().loadState(ToolbeltSettings.Data())
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun reportPath(module: String): Path = Path.of(rootPath, module, "build/reports/dependency-analysis/final-advice.json")

    /** Leaves a report that is a second newer than the script. */
    private fun report(module: String, script: String, json: String) {
        val file = reportPath(module)
        Files.createDirectories(file.parent)
        Files.writeString(file, json)
        Files.setLastModifiedTime(file, FileTime.fromMillis(file("$module/$script").timeStamp + 1000))
    }

    private val listener get() = ExternalSystemTaskNotificationListener.EP_NAME.extensionList.filterIsInstance<DependencyReportListener>().single()

    /**
     * A run in the IDE, as it told us about real ones. [tasks] are those that end, and whether they succeed. [meanwhile] is
     * what happens after its start.
     */
    private fun gradleRuns(vararg tasks: Pair<String, Boolean>, folder: String = rootPath, meanwhile: () -> Unit = {}) {
        val id = ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.EXECUTE_TASK, project)
        listener.onStart(folder, id)
        // The clock and the disk count in thousandths of a second.
        Thread.sleep(5)
        meanwhile()
        for ((task, succeeds) in tasks) {
            val result = if (succeeds) SuccessResultImpl(true) else FailureResultImpl()
            listener.onStatusChange(ExternalSystemBuildEvent(id, FinishEventImpl(task, null, System.currentTimeMillis(), task, result)))
        }
        inBackground { listener.onEnd(folder, id) }
        settle()
    }

    private fun settle() = PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    /** As the plugin writes it. [advice] has `name from to` each, with a dash for none. */
    private fun json(path: String, vararg advice: String): String = advice.joinToString(
        ",", """{"projectPath":"$path","dependencyAdvice":[""", """],"pluginAdvice":[],"moduleAdvice":[],"warning":{"duplicateClasses":[]},"shouldFail":false}""",
    ) { line ->
        val (name, from, to) = line.split(" ")
        val id = name.removeSuffix("+fixtures")
        val capabilities = if (id == name) "" else "\"marina:${id.substringAfterLast(':')}-test-fixtures\""
        val coordinates = if (id.startsWith(":")) """"type":"project","identifier":"$id","buildPath":":""""
        else """"type":"module","identifier":"${id.substringBeforeLast(':')}","resolvedVersion":"${id.substringAfterLast(':')}""""
        listOfNotNull(
            """"coordinates":{$coordinates,"gradleVariantIdentification":{"capabilities":[$capabilities],"attributes":{}}}""",
            from.takeIf { it != "-" }?.let { """"fromConfiguration":"$it"""" }, to.takeIf { it != "-" }?.let { """"toConfiguration":"$it"""" },
        ).joinToString(",", "{", "}")
    }

    private fun open(path: String) = fixture.openFileInEditor(file(path))

    private fun script(text: String, vararg advice: String, name: String = "build.gradle.kts") {
        write("app/$name", text)
        report("app", name, json(":app", *advice))
        open("app/$name")
    }

    /** What is marked, and the message without where it comes from. */
    private fun findings(): List<Pair<String, String>> = fixture.doHighlighting()
        .filter { "(Dependency Analysis, " in it.description.orEmpty() }
        .map { it.text to it.description.substringBefore(" (Dependency Analysis, ") }

    private fun fixes(): List<String> = fixture.getAllQuickFixes().map { it.text }
        .filter { it.startsWith("Remove the unused") || it.startsWith("Change to") || it.startsWith("Declare") }

    /** The script after the fix called [name]. */
    private fun fixed(name: String): String {
        fixture.launchAction(fixture.getAllQuickFixes().first { it.text == name })
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        assertFalse(fixture.editor.document.text, PsiTreeUtil.hasErrorElements(fixture.file))
        return fixture.editor.document.text
    }

    /** As Gradle leaves a report that would say the same: older than the script by now. */
    private fun reportIsOld(module: String, script: String) {
        Files.setLastModifiedTime(reportPath(module), FileTime.fromMillis(file("$module/$script").timeStamp - 5000))
    }

    private fun startAgain(script: String = "app/build.gradle.kts") {
        FileDocumentManager.getInstance().saveAllDocuments()
        delete(script)
    }

    fun `test shows a real report, whatever way the script writes a dependency`() {
        write("app/build.gradle.kts", """
            dependencies {
                implementation(libs.gson)
                implementation("com.squareup.okio:okio:3.9.0")
                implementation(kotlin("reflect"))
                implementation(projects.core.charts)
                implementation(project(":tools"))
                implementation(libs.bundles.text)

                testImplementation("org.hamcrest:hamcrest:${'$'}version") { isTransitive = false }
                testImplementation(testFixtures(project(":tools")))
                testImplementation(project(":tools"))
                api(libs.gson)
            }
            """)
        report("app", "build.gradle.kts", javaClass.getResource("/reports/3.21.0.json")!!.readText())
        open("app/build.gradle.kts")
        assertEquals(
            listOf(
                "dependencies" to "Used in this module but not declared: org.slf4j:slf4j-api, :core:tide",
                "implementation(libs.gson)" to "com.google.code.gson:gson isn't needed as 'implementation'",
                "implementation(\"com.squareup.okio:okio:3.9.0\")" to "com.squareup.okio:okio isn't needed as 'implementation'",
                "implementation" to "org.jetbrains.kotlin:kotlin-reflect should be 'runtimeOnly', not 'implementation'",
                "implementation(projects.core.charts)" to ":core:charts isn't needed as 'implementation'",
                "implementation(project(\":tools\"))" to ":tools isn't needed as 'implementation'",
                "implementation(libs.bundles.text)" to "com.google.code.gson:gson, org.apache.commons:commons-lang3 aren't needed as 'implementation'",
                "testImplementation(\"org.hamcrest:hamcrest:\$version\") { isTransitive = false }" to "org.hamcrest:hamcrest isn't needed as 'testImplementation'",
                "testImplementation(testFixtures(project(\":tools\")))" to ":tools (test fixtures) isn't needed as 'testImplementation'",
            ),
            findings(),
        )
    }

    fun `test shows the same in a Groovy script`() {
        script(
            """
            dependencies {
                implementation libs.gson
                implementation 'com.squareup.okio:okio:3.9.0'
                implementation "org.hamcrest:hamcrest:${'$'}version"
                api(projects.core.charts)
                testImplementation project(':tools')
                testImplementation testFixtures(project(':tools'))
                add('runtimeOnly', libs.lang)
            }
            """,
            "com.google.code.gson:gson:2.11.0 implementation -", "com.squareup.okio:okio:3.9.0 implementation api",
            "org.hamcrest:hamcrest:2.2 implementation compileOnly", ":core:charts api implementation", ":tools+fixtures testImplementation -",
            "org.apache.commons:commons-lang3:3.17.0 runtimeOnly -", ":core:tide - implementation",
            name = "build.gradle",
        )
        assertEquals(
            listOf(
                "dependencies" to "Used in this module but not declared: :core:tide",
                "implementation libs.gson" to "com.google.code.gson:gson isn't needed as 'implementation'",
                "implementation" to "com.squareup.okio:okio is part of this module's API, so it should be 'api', not 'implementation'",
                "implementation" to "org.hamcrest:hamcrest could be 'compileOnly', not 'implementation'",
                "api" to ":core:charts isn't part of this module's API, so it should be 'implementation', not 'api'",
                "testImplementation testFixtures(project(':tools'))" to ":tools (test fixtures) isn't needed as 'testImplementation'",
                "add('runtimeOnly', libs.lang)" to "org.apache.commons:commons-lang3 isn't needed as 'runtimeOnly'",
            ),
            findings(),
        )
    }

    fun `test the fixes in a Kotlin script leave the other lines alone`() {
        val text = """
            dependencies {
                // Reads the timetable
                implementation(libs.gson) // for now
                implementation(libs.okio)

                "implementation"(projects.tools) {
                    exclude(group = "a")
                }
                testImplementation(libs.lang)
            }
            """.trimIndent()
        fun after(fix: String): String {
            script(
                text, "com.google.code.gson:gson:2.11.0 implementation -", "com.squareup.okio:okio:3.9.0 implementation api",
                ":tools implementation runtimeOnly", "org.slf4j:slf4j-api:2.0.13 - implementation", ":core:tide - testImplementation", "a:b:1.0 - api",
            )
            return fixed(fix).also { startAgain() }
        }
        assertEquals(text.replace("    implementation(libs.gson) // for now\n", ""), after("Remove the unused dependency"))
        assertEquals(text.replace("implementation(libs.okio)", "api(libs.okio)"), after("Change to 'api'"))
        assertEquals(text.replace("\"implementation\"", "\"runtimeOnly\""), after("Change to 'runtimeOnly'"))
        assertEquals(text.replace("    }\n", "    }\n    implementation(libs.slf4j.api)\n"), after("Declare implementation(libs.slf4j.api)"))
        assertEquals(text.replace("lang)\n", "lang)\n    testImplementation(projects.core.tide)\n"), after("Declare testImplementation(projects.core.tide)"))
        assertEquals(text.replace("    }\n", "    }\n    api(\"a:b:1.0\")\n"), after("Declare api(\"a:b:1.0\")"))
        assertEquals(
            text.replace("    }\n", "    }\n    implementation(libs.slf4j.api)\n    api(\"a:b:1.0\")\n")
                .replace("lang)\n", "lang)\n    testImplementation(projects.core.tide)\n"),
            after("Declare all 3"),
        )
    }

    fun `test the fixes in a Groovy script write as it does`() {
        val text = "dependencies {\n\timplementation 'a:a:1', { transitive = false }\n\timplementation 'a:b:1'\n}"
        script(text, "a:b:1 implementation -", ":core:tide - implementation", "b:c:2 - api", name = "build.gradle")
        assertSameElements(
            fixes(), "Declare all 2", "Declare implementation project(':core:tide')", "Declare api 'b:c:2'", "Remove the unused dependency",
        )
        assertEquals(text.replace("'a:b:1'\n", "'a:b:1'\n\timplementation project(':core:tide')\n"),
            fixed("Declare implementation project(':core:tide')"))
    }

    fun `test a statement that shares its line leaves the others`() {
        val removals = mapOf(
            "dependencies { implementation(\"a:b:1\") }" to "dependencies { }",
            "dependencies { implementation(\"a:b:1\"); api(\"a:c:1\") }" to "dependencies { api(\"a:c:1\") }",
            "dependencies { api(\"a:c:1\"); implementation(\"a:b:1\") }" to "dependencies { api(\"a:c:1\") }",
            "dependencies {\n    implementation(\"a:b:1\");\n}" to "dependencies {\n}",
            "dependencies {\n    if (x) {\n        implementation(\"a:b:1\") /* why */\n    }\n}" to "dependencies {\n    if (x) {\n    }\n}",
        )
        for ((before, after) in removals) {
            script(before, "a:b:1 implementation -")
            assertEquals(after, fixed("Remove the unused dependency"))
            startAgain()
        }
        val additions = mapOf(
            "dependencies {}" to "dependencies { api(\"a:b:1\") }",
            "dependencies { }" to "dependencies { api(\"a:b:1\") }",
            "dependencies { api(\"a:c:1\") }" to "dependencies { api(\"a:c:1\"); api(\"a:b:1\") }",
            "dependencies { api(\"a:c:1\"); }" to "dependencies { api(\"a:c:1\"); api(\"a:b:1\") }",
            "dependencies { api(\"a:c:1\"); /* why */ }" to "dependencies { api(\"a:c:1\"); /* why */ api(\"a:b:1\") }",
            "dependencies { api(\"a:c:1\") /* why */ }" to "dependencies { api(\"a:c:1\") /* why */; api(\"a:b:1\") }",
            "dependencies { /* none */ }" to "dependencies { /* none */ api(\"a:b:1\") }",
            "dependencies {\n}" to "dependencies {\n    api(\"a:b:1\")\n}",
            "dependencies {\n    // None yet\n\n}" to "dependencies {\n    // None yet\n    api(\"a:b:1\")\n\n}",
        )
        for ((before, after) in additions) {
            script(before, "a:b:1 - api")
            assertEquals(after, fixed("Declare api(\"a:b:1\")"))
            startAgain()
        }
    }

    fun `test all new lines go into a block on one line`() {
        val advice = arrayOf("a:b:1 - implementation", "a:d:1 - testImplementation")
        script("dependencies { api(\"a:c:1\") }", *advice)
        assertEquals("dependencies { api(\"a:c:1\"); implementation(\"a:b:1\"); testImplementation(\"a:d:1\") }", fixed("Declare all 2"))
        startAgain()
        script("dependencies { api 'a:c:1' }", *advice, name = "build.gradle")
        assertEquals("dependencies { api 'a:c:1'; implementation 'a:b:1'; testImplementation 'a:d:1' }", fixed("Declare all 2"))
    }

    fun `test a new line goes into the block itself, next to one like it`() {
        val cases = mapOf(
            "dependencies {\n    api(\"a:c:1\")\n    if (x) {\n        implementation(\"a:d:1\")\n    }\n}" to
                "dependencies {\n    api(\"a:c:1\")\n    NEW\n    if (x) {\n        implementation(\"a:d:1\")\n    }\n}",
            "dependencies {\n    if (x) {\n        implementation(\"a:d:1\")\n    }\n}" to
                "dependencies {\n    if (x) {\n        implementation(\"a:d:1\")\n    }\n    NEW\n}",
            "dependencies {\n    implementation(\"a:c:1\") }\n// End" to "dependencies {\n    implementation(\"a:c:1\")\n    NEW }\n// End",
            "dependencies {\n    implementation(\"a:c:1\") /* one\n    two */\n}" to "dependencies {\n    implementation(\"a:c:1\")\n    NEW /* one\n    two */\n}",
            "dependencies {\n    implementation(\"a:c:1\") /* why */\n    api(\"a:d:1\")\n}" to "dependencies {\n    implementation(\"a:c:1\") /* why */\n    NEW\n    api(\"a:d:1\")\n}",
            "dependencies {\n    implementation(\"a:c:1\"); /* why */ // and\n}" to "dependencies {\n    implementation(\"a:c:1\"); /* why */ // and\n    NEW\n}",
            "dependencies {\n    implementation(\"a:c:1\") /* why */ }" to "dependencies {\n    implementation(\"a:c:1\") /* why */\n    NEW }",
            "dependencies {\n    implementation(\"a:c:1\"); /* x */ api(\"a:d:1\") /* y */\n}" to
                "dependencies {\n    implementation(\"a:c:1\")\n    NEW; /* x */ api(\"a:d:1\") /* y */\n}",
            "dependencies {\n    implementation(\"a:c:1\"); // one\n}" to "dependencies {\n    implementation(\"a:c:1\"); // one\n    NEW\n}",
            "dependencies { // Keep short\n}" to "dependencies { // Keep short\n    NEW\n}",
            "dependencies { api(\"a:c:1\")\n}" to "dependencies { api(\"a:c:1\")\n    NEW\n}",
        )
        for ((before, after) in cases) {
            script(before, "a:b:1 - implementation")
            assertEquals(after.replace("NEW", "implementation(\"a:b:1\")"), fixed("Declare implementation(\"a:b:1\")"))
            startAgain()
        }
        script("dependencies {\n    if (x) {\n        implementation 'a:d:1'\n    }\n}", "a:b:1 - implementation", name = "build.gradle")
        assertEquals("dependencies {\n    if (x) {\n        implementation 'a:d:1'\n    }\n    implementation 'a:b:1'\n}", fixed("Declare implementation 'a:b:1'"))
    }

    fun `test declaring twice adds nothing the second time`() {
        script("dependencies {\n    api(\"a:c:1\")\n}", "a:b:1 - implementation", "a:d:1 - testImplementation")
        fixture.doHighlighting()
        val fixes = fixture.getAllQuickFixes().associateBy { it.text }
        fixture.launchAction(fixes.getValue("Declare implementation(\"a:b:1\")"))
        // From the menu as it still was before the editor looked again.
        repeat(2) { fixture.launchAction(fixes.getValue("Declare all 2")) }
        assertEquals("dependencies {\n    api(\"a:c:1\")\n    implementation(\"a:b:1\")\n    testImplementation(\"a:d:1\")\n}", fixture.editor.document.text)
    }

    fun `test a new line is written as the script writes its others`() {
        script("dependencies {\n    \"implementation\"(\"a:c:1\")\n}", "a:b:1 - implementation")
        assertEquals("dependencies {\n    \"implementation\"(\"a:c:1\")\n    \"implementation\"(\"a:b:1\")\n}", fixed("Declare \"implementation\"(\"a:b:1\")"))
        startAgain()
        write("gradle/tools.versions.toml", "[libraries]\nplay-object = \"a:b:1\"")
        FakeSync.catalogs(project, mapOf(file("") to mapOf("kit" to file("gradle/tools.versions.toml"))))
        script("dependencies {\n    implementation(\"a:c:1\")\n}", "a:b:1 - implementation")
        assertEquals(listOf("Declare implementation(kit.play.`object`)"), fixes())
        startAgain()
        script("dependencies {\n    implementation 'a:c:1'\n}", "a:b:1 - implementation", name = "build.gradle")
        assertEquals(listOf("Declare implementation kit.play.object"), fixes())
    }

    fun `test source sets have configurations of their own`() {
        script(
            """
            kotlin {
                sourceSets {
                    commonMain.dependencies {
                        implementation(libs.gson)
                        implementation(libs.okio)
                    }
                    val jvmMain by getting {
                        dependencies {
                            implementation(libs.gson)
                        }
                    }
                }
            }
            kotlin {
                sourceSets.named("jvmTest").dependencies {
                    implementation(libs.lang)
                }
            }
            dependencies {
                implementation(libs.okio)
            }
            """,
            "org.apache.commons:commons-lang3:3.17.0 jvmTestImplementation -",
            "com.google.code.gson:gson:2.11.0 commonMainImplementation -", "com.squareup.okio:okio:3.9.0 commonMainImplementation commonMainApi",
            "com.google.code.gson:gson:2.11.0 jvmMainImplementation commonMainImplementation",
            "org.slf4j:slf4j-api:2.0.13 - jvmMainImplementation", "a:b:1 - iosMainImplementation",
        )
        assertEquals(
            listOf(
                "implementation(libs.gson)" to "com.google.code.gson:gson isn't needed as 'implementation'",
                "implementation" to "com.squareup.okio:okio is part of this module's API, so it should be 'api', not 'implementation'",
                "dependencies" to "Used in this module but not declared: org.slf4j:slf4j-api",
                "implementation" to "com.google.code.gson:gson should be 'commonMainImplementation', not 'jvmMainImplementation'",
                "implementation(libs.lang)" to "org.apache.commons:commons-lang3 isn't needed as 'implementation'",
                "dependencies" to "Used in this module but not declared: a:b",
            ),
            findings(),
        )
        assertSameElements(
            fixes(), "Remove the unused dependency", "Remove the unused dependency", "Change to 'api'", "Declare implementation(libs.slf4j.api)",
            "Declare iosMainImplementation(\"a:b:1\")",
        )
    }

    fun `test a test suite is not the fixtures`() {
        script(
            """
            testing {
                suites {
                    val test by getting(JvmTestSuite::class) {
                        dependencies {
                            implementation(libs.gson)
                        }
                    }
                }
            }
            dependencies {
                testFixturesImplementation(libs.gson)
            }
            """,
            "com.google.code.gson:gson:2.11.0 testImplementation -", "a:b:1 - testFixturesApi", "a:c:1 - testImplementation",
        )
        assertEquals(
            listOf(
                "dependencies" to "Used in this module but not declared: a:c",
                "implementation(libs.gson)" to "com.google.code.gson:gson isn't needed as 'implementation'",
                "dependencies" to "Used in this module but not declared: a:b",
            ),
            findings(),
        )
    }

    fun `test blocks about other projects and unclear lines are left alone`() {
        script(
            """
            buildscript { dependencies { implementation("a:b:1") } }
            subprojects { dependencies { implementation("a:b:1") } }
            project(":tools").dependencies { implementation("a:b:1") }
            rootProject.dependencies { implementation("a:b:1") }
            test.dependencies { implementation("a:b:1") }
            project(":tools").afterEvaluate { dependencies { implementation("a:b:1") } }
            project(":tools").plugins.withId("java") { dependencies { implementation("a:b:1") } }
            tools.afterEvaluate { dependencies { implementation("a:b:1") } }
            allprojects { afterEvaluate { dependencies { implementation("a:b:1") } } }
            configure(subprojects) { dependencies { implementation("a:b:1") } }
            configure(listOf(project(":tools"))) { afterEvaluate { dependencies { implementation("a:b:1") } } }
            project(":tools").kotlin { sourceSets { commonMain.dependencies { implementation("a:b:1") } } }
            project(":tools").kotlin { sourceSets { commonMain { dependencies { implementation("a:b:1") } } } }
            project(":tools").kotlin { dependencies { implementation("a:b:1") } }
            project(":tools").kotlin.sourceSets.commonMain.dependencies { implementation("a:b:1") }
            project(":tools").kotlin.sourceSets.named("commonMain").dependencies { implementation("a:b:1") }
            subprojects { kotlin { sourceSets { commonMain.dependencies { implementation("a:b:1") } } } }
            project(":tools") { dependencies { implementation("a:b:1") } }
            dependencies {
                constraints { implementation("a:b:1") }
                implementation(platform("a:b:1"))
                implementation(project(":tools", "other"))
                if (x) implementation("a:b:1")
                listOf("a:b:1").forEach { implementation(it) }
            }
            """,
            "a:b:1 implementation -", ":tools implementation -", "a:b:1 testImplementation -", "a:b:1 commonMainImplementation -",
        )
        assertEmpty(findings())
    }

    fun `test blocks of another project in a Groovy script are left alone too`() {
        script(
            """
            subprojects { dependencies { implementation 'a:b:1' } }
            allprojects { afterEvaluate { dependencies { implementation 'a:b:1' } } }
            configure(subprojects) { dependencies { implementation 'a:b:1' } }
            project(':tools').afterEvaluate { dependencies { implementation 'a:b:1' } }
            project(':tools').kotlin { sourceSets { commonMain { dependencies { implementation 'a:b:1' } } } }
            """,
            "a:b:1 implementation -", "a:b:1 commonMainImplementation -", name = "build.gradle",
        )
        assertEmpty(findings())
    }

    fun `test the module's own blocks count, whatever is in front of them`() {
        for (own in listOf(
            "afterEvaluate { dependencies { LINE } }", "project.afterEvaluate { dependencies { LINE } }", "project.dependencies { LINE }",
            "plugins.withId(\"java\") { dependencies { LINE } }", "project.pluginManager.withPlugin(\"java\") { dependencies { LINE } }",
        )) {
            script(own.replace("LINE", "implementation(\"a:b:1\")"), "a:b:1 implementation -")
            assertSize(1, findings())
            startAgain()
        }
        for (own in listOf(
            "kotlin { dependencies { LINE } }", "project.kotlin { sourceSets { commonMain.dependencies { LINE } } }",
            "sourceSets.commonMain.dependencies { LINE }", "sourceSets.getByName(\"commonMain\").dependencies { LINE }",
            "kotlin { sourceSets { val commonMain by getting { dependencies { LINE } } } }",
        )) {
            script(own.replace("LINE", "implementation(\"a:b:1\")"), "a:b:1 commonMainImplementation -")
            assertSize(1, findings())
            startAgain()
        }
    }

    fun `test nothing is added to the block of another project`() {
        for (name in listOf("build.gradle.kts", "build.gradle")) {
            val text = "project(\":tools\").dependencies {\n    implementation(\"a:c:1\")\n}"
            script(text, "a:b:1 - implementation", "a:c:1 implementation -", name = name)
            assertEmpty(findings())
            startAgain("app/$name")
        }
    }

    fun `test part of a library is another dependency`() {
        val text = "dependencies {\n    implementation(\"a:b:1\") { capabilities { requireCapability(\"a:b-extra\") } }\n}"
        script(text, "a:b:1 implementation -")
        assertEmpty("the advice is about all of it", findings())
        startAgain()
        write("app/build.gradle.kts", "dependencies {\n    implementation(\"a:b:1\")\n}")
        fun reportOn(capability: String) {
            report("app", "build.gradle.kts", json(":app", "a:b:1 implementation -").replace("\"capabilities\":[]", "\"capabilities\":[\"$capability\"]"))
        }
        reportOn("a:b-extra")
        open("app/build.gradle.kts")
        assertEmpty("the advice is about a part", findings())
        reportOn("a:b")
        Files.setLastModifiedTime(reportPath("app"), FileTime.fromMillis(System.currentTimeMillis() + 5000))
        gradleRuns()
        assertSize(1, findings())
    }

    fun `test part of a bundle is only pointed out`() {
        script("dependencies {\n    implementation(libs.bundles.text)\n}", "com.google.code.gson:gson:2.11.0 implementation -")
        assertEquals(listOf("implementation(libs.bundles.text)" to "com.google.code.gson:gson, from this bundle, isn't needed as 'implementation'"), findings())
        assertEmpty(fixes())
    }

    fun `test says nothing about a script that has changed since`() {
        val text = "dependencies {\n    implementation(libs.gson)\n    api(libs.gson)\n}\n"
        script(text, "com.google.code.gson:gson:2.11.0 implementation -", "com.google.code.gson:gson:2.11.0 api -")
        assertSize(2, findings())
        fixed("Remove the unused dependency")
        assertEmpty("unsaved", findings())
        FileDocumentManager.getInstance().saveAllDocuments()
        for ((millis, count) in listOf(-1L to 0, 1L to 1)) {
            Files.setLastModifiedTime(reportPath("app"), FileTime.fromMillis(file("app/build.gradle.kts").timeStamp + millis))
            gradleRuns()
            assertSize(count, findings())
        }
    }

    fun `test says nothing without a report it understands`() {
        val known = json(":app", "a:b:1 implementation -")
        script("dependencies {\n    implementation(\"a:b:1\")\n}\n", "a:b:1 implementation -")
        assertSize(1, findings())
        val others = listOf(
            "", "{", "[]", "null", "{}", known.replace("projectPath", "path"), known.replace("dependencyAdvice", "advice"),
            known.replace("coordinates", "dependency"), known.replace("identifier", "id"), known.replace("fromConfiguration", "from"),
            known.replace("\"type\"", "\"kind\""), known.replace("\"implementation\"", "[1]"), known.dropLast(20),
            known.replace("\"module\"", "\"satellite\""),
        )
        for ((index, other) in others.withIndex()) {
            assertFalse(other, other == known)
            report("app", "build.gradle.kts", other)
            // A file with the same time isn't read again.
            Files.setLastModifiedTime(reportPath("app"), FileTime.fromMillis(System.currentTimeMillis() + 5000 + index))
            gradleRuns()
            assertEmpty(other, findings())
            // So that the next one has something to hide.
            report("app", "build.gradle.kts", known)
            gradleRuns()
            assertSize(1, findings())
        }
        Files.delete(reportPath("app"))
        gradleRuns()
        assertEmpty("no report", findings())
    }

    /** What the last sync knows of the module that the scripts are in. */
    private fun syncWith(vararg extensions: String) {
        val project = ProjectData(GradleConstants.SYSTEM_ID, "marina", rootPath, rootPath)
        val data = ModuleData(":app", GradleConstants.SYSTEM_ID, "", ":app", "$rootPath/app", "$rootPath/app").apply { gradlePath = ":app" }
        ExternalSystemModulePropertyManager.getInstance(fixture.module).setExternalOptions(GradleConstants.SYSTEM_ID, data, project)
        val synced = DefaultGradleExtensions().also { all -> extensions.forEach { all.extensions += DefaultGradleExtension(it, "some.Type") } }
        GradleExtensionsSettings.getInstance(this.project).add(rootPath, mapOf<String, GradleExtensions>(":app" to synced))
    }

    fun `test finds the report of a build that puts its files somewhere else`() {
        script("dependencies {\n    implementation(\"a:b:1\")\n}")
        Files.delete(reportPath("app"))
        assertEmpty(findings())
        val app = DefaultExternalProject().apply {
            path = ":app"
            projectDir = File(rootPath, "app")
            buildDir = File(rootPath, "out/app")
        }
        val all = DefaultExternalProject().apply {
            path = ":"
            projectDir = File(rootPath)
            buildDir = File(rootPath, "out")
            childProjects = mapOf("app" to app)
        }
        val structure = DataNode(ProjectKeys.PROJECT, ProjectData(GradleConstants.SYSTEM_ID, "marina", rootPath, rootPath), null)
        structure.createChild(ExternalProjectDataCache.KEY, all)
        ProjectDataManagerImpl.getInstance().updateExternalProjectData(project, InternalExternalProjectInfo(GradleConstants.SYSTEM_ID, rootPath, structure))

        val report = Path.of(rootPath, "out/app/reports/dependency-analysis/final-advice.json")
        Files.createDirectories(report.parent)
        Files.writeString(report, json(":app", "a:b:1 implementation -"))
        Files.setLastModifiedTime(report, FileTime.fromMillis(file("app/build.gradle.kts").timeStamp + 1000))
        gradleRuns()
        assertSize(1, findings())
    }

    fun `test an old report says nothing once the plugin is gone`() {
        script("dependencies {\n    implementation(\"a:b:1\")\n}", "a:b:1 implementation -")
        syncWith("java", "dependencyAnalysis")
        assertSize(1, findings())
        assertTrue(isCheckOffered())
        syncWith("java")
        refreshOpenEditors(project)
        settle()
        assertEmpty(findings())
        assertFalse(isCheckOffered())
    }

    fun `test a script that belongs to no module gets nothing`() {
        write("notes/extra.gradle.kts", "dependencies {\n    implementation(\"a:b:1\")\n}")
        report("notes", "extra.gradle.kts", json(":notes", "a:b:1 implementation -"))
        open("notes/extra.gradle.kts")
        assertEmpty(findings())
    }

    fun `test switching off and on again`() {
        script("dependencies {\n    implementation(libs.gson)\n}", "com.google.code.gson:gson:2.11.0 implementation -")
        assertSize(1, findings())
        settings.change { it.copy(dependencyFindings = false) }
        settle()
        assertEmpty(findings())
        assertFalse(isCheckOffered())
        settings.change { it.copy(dependencyFindings = true) }
        settle()
        assertSize(1, findings())
        assertTrue(isCheckOffered())
        ToolbeltSettings.getInstance().setEnabled("catalogs", false)
        settle()
        assertEmpty(findings())
        assertFalse(isCheckOffered())
    }

    private class Probe(private val action: AnAction) : AnAction() {
        override fun getActionUpdateThread() = action.actionUpdateThread
        override fun update(e: AnActionEvent) = action.update(e)
        override fun actionPerformed(e: AnActionEvent) = Unit
    }

    private fun isCheckOffered() = fixture.testAction(Probe(ActionManager.getInstance().getAction(CHECK))).isEnabledAndVisible

    private fun recordRuns(): List<ExternalSystemTaskExecutionSettings> {
        val runs = mutableListOf<ExternalSystemTaskExecutionSettings>()
        project.replaceService(GradleTaskRunner::class.java, GradleTaskRunner { runs += it }, testRootDisposable)
        return runs
    }

    private fun check(runs: List<ExternalSystemTaskExecutionSettings>): ExternalSystemTaskExecutionSettings {
        val before = runs.size
        fixture.testAction(ActionManager.getInstance().getAction(CHECK))
        PlatformTestUtil.waitWithEventsDispatching("Gradle was never asked", { runs.size > before }, 30)
        return runs.last()
    }

    private val unused = "dependencies {\n    implementation(libs.gson)\n}"
    private val unusedAdvice = "com.google.code.gson:gson:2.11.0 implementation -"

    private fun edit(text: String = "// Another comment\n") {
        WriteCommandAction.runWriteCommandAction(project) { fixture.editor.document.insertString(0, text) }
        FileDocumentManager.getInstance().saveAllDocuments()
        Thread.sleep(5)
    }

    fun `test a check runs the plugin's task for the module`() {
        val runs = recordRuns()
        script(unused, unusedAdvice)
        assertEmpty("never without a click", runs)
        WriteCommandAction.runWriteCommandAction(project) { fixture.editor.document.insertString(0, "// Another comment\n") }
        val run = check(runs)
        assertEquals(listOf(":app:projectHealth"), run.taskNames)
        assertEquals(rootPath, run.externalProjectPath)
        assertFalse("Gradle has to see the change", FileDocumentManager.getInstance().isFileModified(file("app/build.gradle.kts")))
    }

    fun `test a check from the top script is about every module`() {
        val runs = recordRuns()
        write("build.gradle.kts")
        report("", "build.gradle.kts", json(":"))
        open("build.gradle.kts")
        assertEquals(listOf(":buildHealth"), check(runs).taskNames)
    }

    fun `test a check in an included build runs the task of that build`() {
        val runs = recordRuns()
        save("settings.gradle.kts", "include(\":app\")\nincludeBuild(\"pier\")")
        write("pier/settings.gradle.kts", "include(\":deck\")")
        write("pier/deck/build.gradle.kts", "dependencies {\n    implementation(\"a:b:1\")\n}")
        report("pier/deck", "build.gradle.kts", json(":deck", "a:b:1 implementation -"))
        open("pier/deck/build.gradle.kts")
        assertSize(1, findings())
        val run = check(runs)
        assertEquals(listOf(":pier:deck:projectHealth"), run.taskNames)
        assertEquals(rootPath, run.externalProjectPath)
        edit()
        reportIsOld("pier/deck", "build.gradle.kts")
        gradleRuns(":deck:filterAdvice" to true)
        assertEmpty("another module", findings())
        gradleRuns(":pier:deck:filterAdvice" to true)
        assertSize(1, findings())
    }

    fun `test a script of no module says so when checked`() {
        val runs = recordRuns()
        val hints = mutableListOf<String>()
        val recorder = object : HintManagerImpl() {
            override fun showErrorHint(editor: Editor, text: String) { hints += text }
        }
        ApplicationManager.getApplication().replaceService(HintManager::class.java, recorder, testRootDisposable)
        write("notes/extra.gradle.kts")
        report("notes", "extra.gradle.kts", json(":notes"))
        open("notes/extra.gradle.kts")
        fixture.testAction(ActionManager.getInstance().getAction(CHECK))
        PlatformTestUtil.waitWithEventsDispatching("No answer", { hints.isNotEmpty() }, 30)
        assertTrue(hints.single(), hints.single().startsWith("No Gradle module has this script"))
        assertEmpty(runs)
    }

    fun `test a run counts for each module it looked at, even if the report stays the same`() {
        write("tools/build.gradle", unused)
        report("tools", "build.gradle", json(":tools", unusedAdvice))
        delete("tools/build.gradle.kts")
        script(unused, unusedAdvice)
        edit()
        open("tools/build.gradle")
        edit()
        reportIsOld("app", "build.gradle.kts")
        reportIsOld("tools", "build.gradle")
        gradleRuns(":app:compileJava" to true)
        assertEmpty("it has done something else", findings())
        gradleRuns(":app:filterAdvice" to true, ":tools:filterAdvice" to true, ":buildHealth" to true)
        assertSize(1, findings())
        open("app/build.gradle.kts")
        assertSize(1, findings())
    }

    fun `test a run that fails because of its findings counts, but not one that found nothing out`() {
        script(unused, unusedAdvice)
        edit()
        reportIsOld("app", "build.gradle.kts")
        gradleRuns(":app:filterAdvice" to false)
        assertEmpty(findings())
        gradleRuns(":app:filterAdvice" to true, ":app:projectHealth" to false)
        assertSize(1, findings())
    }

    fun `test a report is about the script as it was when Gradle started`() {
        script(unused, unusedAdvice)
        gradleRuns(":app:filterAdvice" to true) {
            edit()
            report("app", "build.gradle.kts", json(":app", unusedAdvice))
            Files.setLastModifiedTime(reportPath("app"), FileTime.fromMillis(System.currentTimeMillis()))
            assertEmpty("while it runs", findings())
        }
        assertEmpty("after it", findings())
        gradleRuns(":app:filterAdvice" to true)
        assertSize(1, findings())
    }

    fun `test a run can start in the folder of a module`() {
        script(unused, unusedAdvice)
        edit()
        reportIsOld("app", "build.gradle.kts")
        gradleRuns(":app:filterAdvice" to true, folder = "$rootPath/app")
        assertSize(1, findings())
        gradleRuns(":app:filterAdvice" to true, folder = "$rootPath/app") {
            edit()
            Files.setLastModifiedTime(reportPath("app"), FileTime.fromMillis(System.currentTimeMillis()))
        }
        assertEmpty(findings())
    }

    fun `test a run of an included build on its own`() {
        save("settings.gradle.kts", "include(\":app\")\nincludeBuild(\"pier\")")
        write("pier/settings.gradle.kts", "include(\":app\")")
        write("pier/app/build.gradle.kts", unused)
        report("pier/app", "build.gradle.kts", json(":app", unusedAdvice))
        script(unused, unusedAdvice)
        edit()
        reportIsOld("app", "build.gradle.kts")
        open("pier/app/build.gradle.kts")
        edit()
        reportIsOld("pier/app", "build.gradle.kts")
        gradleRuns(":app:filterAdvice" to true, folder = "$rootPath/pier/app")
        assertSize(1, findings())
        open("app/build.gradle.kts")
        assertEmpty("the module with that path in the main build", findings())
    }

    fun `test never offers what is there by now`() {
        script(
            "dependencies {\n    implementation(libs.okio)\n    api(libs.gson)\n    testImplementation(libs.lang)\n}",
            "com.squareup.okio:okio:3.9.0 - implementation", "com.google.code.gson:gson:2.11.0 - implementation",
            "org.apache.commons:commons-lang3:3.17.0 - implementation",
        )
        assertEquals(listOf("dependencies" to "Used in this module but not declared: org.apache.commons:commons-lang3"), findings())
    }

    fun `test offered only where the plugin is`() {
        write("app/build.gradle.kts", "dependencies { }")
        open("app/build.gradle.kts")
        assertFalse("no sync, no report", isCheckOffered())
        report("app", "build.gradle.kts", json(":app"))
        assertTrue("a report", isCheckOffered())
        open("settings.gradle.kts")
        assertFalse(isCheckOffered())
        open("gradle/libs.versions.toml")
        assertFalse(isCheckOffered())
    }

    fun `test every unused dependency can go at once, and one undo brings them back`() {
        val text = "dependencies {\n    implementation(\"a:a:1\")\n    api(\"a:b:1\")\n    implementation(\"a:c:1\")\n}"
        script(text, "a:a:1 implementation -", "a:c:1 implementation -")
        fixture.editor.caretModel.moveToOffset(text.indexOf("a:a"))
        fixture.doHighlighting()
        val fix = fixture.availableIntentions
        val all = fix.singleOrNull { it.text.startsWith("Fix all") } ?: throw AssertionError(fix.map { it.text }.toString())
        fixture.launchAction(all)
        assertEquals("dependencies {\n    api(\"a:b:1\")\n}", fixture.editor.document.text)
        // It asks first, as after any "Fix all".
        TestDialogManager.setTestDialog(TestDialog.OK, testRootDisposable)
        fixture.performEditorAction(IdeActions.ACTION_UNDO)
        assertEquals(text, fixture.editor.document.text)
    }
}
