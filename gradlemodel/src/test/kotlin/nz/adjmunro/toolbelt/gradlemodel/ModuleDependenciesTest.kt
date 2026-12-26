package nz.adjmunro.toolbelt.gradlemodel

import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.psi.PsiDocumentManager
import nz.adjmunro.toolbelt.gradlemodel.testing.LinkedGradleTestCase
import nz.adjmunro.toolbelt.gradlemodel.testing.SyncedModule
import nz.adjmunro.toolbelt.gradlemodel.testing.SyncedSourceSet

/** How modules depend on each other, from the build scripts, from a sync, and from both when they disagree. */
class ModuleDependenciesTest : LinkedGradleTestCase() {
    /** `:a -> :b`, with `(tests)` or `(synced)` after it. */
    private fun dependencies(): List<String> = inBackground { readAction { moduleDependencies(project) } }.map { dependency ->
        "${dependency.from.identityPath} -> ${dependency.to.identityPath}" +
            (if (dependency.isForTests) " (tests)" else "") + if (dependency.isDeclared) "" else " (synced)"
    }.sorted()

    private fun assertDependencies(vararg expected: String) = assertEquals(expected.sorted(), dependencies())

    /** Includes [paths], each with a folder but no script yet. */
    private fun modules(vararg paths: String) {
        for (path in paths) fixture.tempDirFixture.findOrCreateDir("sandbox/${dir(path)}")
        write("settings.gradle.kts", paths.joinToString("\n") { "include(\"$it\")" })
    }

    private fun script(path: String, text: String) = write("${dir(path)}/build.gradle.kts", text)

    private fun dir(path: String) = path.trim(':').replace(':', '/')

    /** `dependencies { }` with [lines] in it. */
    private fun needs(vararg lines: String) = "dependencies {\n${lines.joinToString("\n")}\n}"

    /** A module as the IDE has it after a sync, with everything on its classpaths. */
    private fun synced(path: String, main: List<String> = emptyList(), test: List<String> = emptyList()) = SyncedModule(
        path, dir(path),
        sourceSets = listOf(
            SyncedSourceSet("main", main.map { "$it:main" }),
            SyncedSourceSet("test", (main + test).map { "$it:main" } + "$path:main", isTestSuite = true),
        ),
    )

    private fun syncAll(vararg modules: SyncedModule, isNew: Boolean = true) = sync(SyncedModule(":", ""), *modules, isNew = isNew)

    // What a script says

    fun `test the ways a Kotlin script can name a project`() {
        modules(":app", ":a", ":b", ":c", ":d", ":e", ":f", ":app:child", ":core:design-system", ":core:snake_case")
        script(
            ":app",
            needs(
                "implementation(project(\":a\"))", "api(project(path = \":b\"))", "\"debugImplementation\"(project(\":c\")) { isTransitive = false }",
                "add(\"compileOnly\", project(mapOf(\"path\" to \":d\")))", "if (true) { runtimeOnly(platform(rootProject.project(\":e\"))) }",
                "implementation(project(\"child\"))", "implementation(projects.core.designSystem)", "implementation(projects.core.snakeCase)",
            ) + "\ndependencies.implementation(project(\":f\"))",
        )
        assertDependencies(
            ":app -> :a", ":app -> :b", ":app -> :c", ":app -> :d", ":app -> :e", ":app -> :f", ":app -> :app:child",
            ":app -> :core:design-system", ":app -> :core:snake_case",
        )
    }

    fun `test the ways a Groovy script can name a project`() {
        modules(":app", ":a", ":b", ":c", ":d", ":e", ":core:network", ":test-support")
        write(
            "app/build.gradle",
            needs(
                "implementation project(':a')", "api project(path: ':b')", "implementation(project(':c')) { transitive = false }",
                "add('compileOnly', project(\":d\"))", "runtimeOnly project(':e'), 'com.example:library:1.0'", "implementation projects.core.network",
                "testImplementation testFixtures(project(':test-support'))",
            ),
        )
        assertDependencies(
            ":app -> :a", ":app -> :b", ":app -> :c", ":app -> :d", ":app -> :e", ":app -> :core:network", ":app -> :test-support (tests)",
        )
    }

    fun `test dependencies of multiplatform source sets`() {
        modules(":app", ":a", ":b", ":c", ":d", ":e")
        script(
            ":app",
            """
            kotlin {
                sourceSets {
                    commonMain.dependencies { implementation(project(":a")) }
                    val jvmMain by getting { dependencies { api(projects.b) } }
                    commonTest { dependencies { implementation(project(":c")) } }
                    val jvmTest by getting { dependencies { implementation(project(":d")) } }
                    named("androidHostTest").configure { dependencies { implementation(project(":e")) } }
                }
            }
            """,
        )
        assertDependencies(":app -> :a", ":app -> :b", ":app -> :c (tests)", ":app -> :d (tests)", ":app -> :e (tests)")
        write("e/build.gradle", "kotlin { sourceSets { commonMain { dependencies { implementation project(':a') } }\ncommonTest.dependencies { implementation project(':b') } } }")
        assertEquals(listOf(":e -> :a", ":e -> :b (tests)"), dependencies().filter { it.startsWith(":e") })
    }

    fun `test which dependencies are for tests only`() {
        modules(":app", ":a", ":b", ":c", ":d", ":latest", ":both")
        script(
            ":app",
            needs(
                "testImplementation(project(\":a\"))", "androidTestImplementation(project(\":b\"))", "testFixturesApi(project(\":c\"))",
                "latestImplementation(project(\":latest\"))", "testImplementation(project(\":both\"))", "implementation(project(\":both\"))",
            ) + "\ntesting { suites { register<JvmTestSuite>(\"checks\") { dependencies { implementation(project(\":d\")) } } } }",
        )
        assertDependencies(
            ":app -> :a (tests)", ":app -> :b (tests)", ":app -> :c (tests)", ":app -> :d (tests)", ":app -> :latest", ":app -> :both",
        )
    }

    fun `test a project that is named for another reason is no dependency`() {
        modules(":app", ":a")
        script(
            ":app",
            """
            evaluationDependsOn(":a")
            val other = project(":a")
            tasks.register("list") { dependsOn(":a:assemble"); from(project(":a").file("notes")) }
            dependencies {
                constraints { implementation(project(":a")) }
                implementation(files(project(":a").file("x.jar")))
                implementation(project(":gone"))
                implementation(project(":app"))
                // implementation(project(":a"))
            }
            """,
        )
        assertDependencies()
    }

    fun `test a script that declares the dependencies of another project`() {
        modules(":app", ":a", ":b")
        write("build.gradle", "project(':app') { dependencies { implementation project(':a') } }\nsubprojects { dependencies { implementation project(':b') } }")
        // What `subprojects` ends up doing is for the sync to say.
        assertDependencies(":app -> :a")
    }

    fun `test an accessor belongs to the build of its script`() {
        write("settings.gradle.kts", "includeBuild(\"logic\")\ninclude(\":core:network\")")
        script(":core:network", needs("implementation(projects.convention)"))
        write("logic/settings.gradle.kts", "include(\":convention\", \":core:network\")")
        write("logic/core/network/build.gradle.kts")
        write("logic/convention/build.gradle.kts", needs("implementation(projects.core.network)"))
        assertDependencies(":logic:convention -> :logic:core:network")
    }

    fun `test an edit counts before it is saved`() {
        modules(":app", ":a", ":b")
        script(":app", needs("implementation(project(\":a\"))"))
        assertDependencies(":app -> :a")
        val document = FileDocumentManager.getInstance().getDocument(file("app/build.gradle.kts"))!!
        WriteCommandAction.runWriteCommandAction(project) { document.setText(needs("implementation(project(\":b\"))")) }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        assertDependencies(":app -> :b")
    }

    // What only the sync knows

    fun `test a dependency that a plugin adds, and nothing that comes through another`() {
        modules(":app", ":feature", ":core", ":analytics")
        script(":app", needs("implementation(project(\":feature\"))"))
        script(":feature", needs("implementation(project(\":core\"))"))
        syncAll(
            synced(":app", main = listOf(":feature", ":core", ":analytics")),
            synced(":feature", main = listOf(":core", ":analytics")),
            synced(":core"), synced(":analytics"),
        )
        assertDependencies(":app -> :feature", ":feature -> :core", ":feature -> :analytics (synced)")
    }

    fun `test a chain that only the sync knows is a chain`() {
        modules(":a", ":b", ":c", ":d")
        syncAll(synced(":a", main = listOf(":d", ":c", ":b")), synced(":b", main = listOf(":d", ":c")), synced(":c", main = listOf(":d")), synced(":d"))
        assertDependencies(":a -> :b (synced)", ":b -> :c (synced)", ":c -> :d (synced)")
    }

    fun `test the tests of a module have what the module has, and that is no news`() {
        modules(":app", ":core", ":fakes", ":clock", ":plain")
        script(":app", needs("implementation(project(\":core\"))"))
        script(":fakes", needs("implementation(project(\":clock\"))"))
        syncAll(
            // A plugin adds `:fakes`, and `:clock` comes with it.
            synced(":app", main = listOf(":core"), test = listOf(":fakes", ":clock")),
            synced(":core"), synced(":fakes", main = listOf(":clock")), synced(":clock"), synced(":plain"),
        )
        assertDependencies(":app -> :core", ":app -> :fakes (tests) (synced)", ":fakes -> :clock")
    }

    fun `test a circle through tests`() {
        modules(":model", ":testing")
        script(":model", needs("testImplementation(project(\":testing\"))"))
        script(":testing", needs("api(project(\":model\"))"))
        syncAll(synced(":model", test = listOf(":testing")), synced(":testing", main = listOf(":model")))
        assertDependencies(":model -> :testing (tests)", ":testing -> :model")

        save("model/build.gradle.kts", "")
        save("testing/build.gradle.kts", "")
        syncAll(synced(":model", test = listOf(":testing")), synced(":testing", main = listOf(":model")))
        assertDependencies(":model -> :testing (tests) (synced)", ":testing -> :model (synced)")
    }

    fun `test what a module's fixtures need comes with them`() {
        modules(":app", ":core", ":plain")
        script(":app", needs("testImplementation(testFixtures(project(\":core\")))"))
        script(":core", needs("testFixturesImplementation(project(\":plain\"))"))
        syncAll(
            SyncedModule(
                ":app", "app",
                sourceSets = listOf(SyncedSourceSet("main"), SyncedSourceSet("unitTest", listOf(":app:main", ":core:testFixtures", ":core:main", ":plain:main"), isTestSuite = true)),
            ),
            SyncedModule(":core", "core", sourceSets = listOf(SyncedSourceSet("main"), SyncedSourceSet("testFixtures", listOf(":core:main", ":plain:main"), isTestSuite = true))),
            synced(":plain"),
        )
        assertDependencies(":app -> :core (tests)", ":core -> :plain (tests)")
    }

    fun `test Android and multiplatform source sets belong to their module`() {
        modules(":app", ":shared", ":clock", ":fakes")
        syncAll(
            SyncedModule(
                ":app", "app",
                sourceSets = listOf(
                    SyncedSourceSet("main", listOf(":shared:androidMain", ":shared:commonMain")),
                    SyncedSourceSet("androidTest", listOf(":app:main", ":shared:androidMain", ":shared:commonMain", ":fakes:main"), isTestSuite = true),
                ),
            ),
            SyncedModule(
                ":shared", "shared",
                sourceSets = listOf(
                    SyncedSourceSet("commonMain", listOf(":clock:commonMain")),
                    SyncedSourceSet("androidMain", listOf(":shared:commonMain", ":clock:commonMain")),
                    SyncedSourceSet("commonTest", listOf(":shared:commonMain", ":clock:commonMain"), isTestSuite = true),
                ),
            ),
            SyncedModule(":clock", "clock", sourceSets = listOf(SyncedSourceSet("commonMain"))),
            synced(":fakes"),
        )
        assertDependencies(":app -> :shared (synced)", ":app -> :fakes (tests) (synced)", ":shared -> :clock (synced)")
    }

    fun `test a test suite that is not called a test`() {
        modules(":app", ":driver")
        syncAll(
            SyncedModule(":app", "app", sourceSets = listOf(SyncedSourceSet("main"), SyncedSourceSet("smoke", listOf(":driver:main"), isTestSuite = true))),
            synced(":driver"),
        )
        assertDependencies(":app -> :driver (tests) (synced)")
    }

    fun `test a dependency on a module of an included build`() {
        write("settings.gradle.kts", "includeBuild(\"library\")\ninclude(\":app\")")
        write("library/settings.gradle.kts", "include(\":api\", \":base\")")
        write("library/base/build.gradle.kts")
        write("app/build.gradle.kts")
        write("library/api/build.gradle.kts", needs("implementation(project(\":base\"))"))
        syncAll(
            synced(":app", main = listOf(":library:api", ":library:base")),
            SyncedModule(":", "library", identity = ":library"),
            SyncedModule(":api", "library/api", identity = ":library:api", sourceSets = listOf(SyncedSourceSet("main", listOf(":library:base:main")))),
            SyncedModule(":base", "library/base", identity = ":library:base", sourceSets = listOf(SyncedSourceSet("main"))),
        )
        assertDependencies(":app -> :library:api (synced)", ":library:api -> :library:base")
    }

    // What has changed since the sync

    private fun syncedShop(isNew: Boolean = true) = syncAll(
        synced(":app", main = listOf(":feature", ":core", ":analytics", ":logging")),
        synced(":feature", main = listOf(":core", ":analytics", ":logging")),
        synced(":core"), synced(":analytics", main = listOf(":logging")), synced(":logging"),
        isNew = isNew,
    )

    private fun shop() {
        modules(":app", ":feature", ":core", ":analytics", ":logging")
        script(":app", needs("implementation(project(\":feature\"))"))
        script(":feature", needs("implementation(project(\":core\"))"))
        script(":analytics", needs("implementation(projects.logging)"))
    }

    fun `test a dependency removed from a script doesn't come back, nor does what came with it`() {
        shop()
        syncedShop()
        save("app/build.gradle.kts", "")
        assertDependencies(":feature -> :core", ":feature -> :analytics (synced)", ":analytics -> :logging")

        syncAndFail()
        save("analytics/build.gradle.kts", needs())
        assertDependencies(":feature -> :core", ":feature -> :analytics (synced)")
    }

    fun `test a dependency removed before anyone asked, and one removed while the script isn't saved`() {
        shop()
        syncedShop()
        val document = FileDocumentManager.getInstance().getDocument(file("feature/build.gradle.kts"))!!
        WriteCommandAction.runWriteCommandAction(project) { document.setText("") }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        assertDependencies(":app -> :feature", ":feature -> :analytics (synced)", ":analytics -> :logging")
    }

    fun `test a dependency removed after a restart, before anyone asked`() {
        shop()
        // Whoever waits for changes is there from the start.
        GradleChanges.getInstance(project)
        syncedShop(isNew = false)
        val document = FileDocumentManager.getInstance().getDocument(file("app/build.gradle.kts"))!!
        WriteCommandAction.runWriteCommandAction(project) { document.setText("// Later") }
        WriteCommandAction.runWriteCommandAction(project) { document.setText("") }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        assertDependencies(":feature -> :core", ":feature -> :analytics (synced)", ":analytics -> :logging")
    }

    fun `test a dependency that a loop adds, removed from the script`() {
        modules(":app", ":a", ":b")
        val loop = "listOf(\":a\", \":b\").forEach { dependencies.add(\"implementation\", project(it)) }"
        script(":app", loop)
        assertDependencies()
        syncAll(synced(":app", main = listOf(":a", ":b")), synced(":a"), synced(":b"))
        assertDependencies(":app -> :a (synced)", ":app -> :b (synced)")
        save("app/build.gradle.kts", loop.replace("\":a\", ", ""))
        assertDependencies(":app -> :b (synced)")
    }

    fun `test a dependency that a parent adds to every module, removed there`() {
        modules(":app", ":a", ":b")
        write("build.gradle", "subprojects { dependencies { implementation project(':b') } }")
        syncAll(synced(":app", main = listOf(":b")), synced(":a", main = listOf(":b")), synced(":b"))
        assertDependencies(":app -> :b (synced)", ":a -> :b (synced)")
        save("build.gradle", "subprojects { }")
        assertDependencies()
    }

    fun `test a dependency that becomes one for tests, and one that gets declared`() {
        shop()
        syncedShop()
        save("feature/build.gradle.kts", needs("testImplementation(project(\":core\"))", "implementation(project(\":analytics\"))"))
        assertDependencies(":app -> :feature", ":feature -> :core (tests)", ":feature -> :analytics", ":analytics -> :logging")
    }

    fun `test a script turned from Groovy into Kotlin`() {
        modules(":app", ":a", ":b")
        write("app/build.gradle", needs("implementation project(':a')", "implementation project(':b')"))
        syncAll(synced(":app", main = listOf(":a", ":b")), synced(":a"), synced(":b"))
        delete("app/build.gradle")
        script(":app", needs("implementation(project(\":a\"))"))
        assertDependencies(":app -> :a")
    }

    fun `test a module removed from the settings script takes its dependencies with it`() {
        shop()
        syncedShop()
        save("settings.gradle.kts", listOf(":app", ":core", ":analytics", ":logging").joinToString("\n") { "include(\"$it\")" })
        assertDependencies(":analytics -> :logging")
    }

    fun `test the next sync has the last word`() {
        shop()
        syncedShop()
        save("app/build.gradle.kts", "")
        syncAll(
            // The plugin adds what the script had before.
            synced(":app", main = listOf(":feature", ":core", ":analytics", ":logging")),
            synced(":feature", main = listOf(":core", ":analytics", ":logging")),
            synced(":core"), synced(":analytics", main = listOf(":logging")), synced(":logging"),
        )
        assertDependencies(":app -> :feature (synced)", ":feature -> :core", ":feature -> :analytics (synced)", ":analytics -> :logging")
    }
}
