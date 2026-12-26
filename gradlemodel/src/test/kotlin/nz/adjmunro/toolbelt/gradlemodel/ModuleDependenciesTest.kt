package nz.adjmunro.toolbelt.gradlemodel

import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.PlatformTestUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import nz.adjmunro.toolbelt.gradlemodel.testing.LinkedGradleTestCase
import nz.adjmunro.toolbelt.gradlemodel.testing.SyncedModule
import nz.adjmunro.toolbelt.gradlemodel.testing.SyncedSourceSet
import java.nio.file.Files
import java.nio.file.Path

/** How modules depend on each other, from the build scripts, from a sync, and from both when they disagree. */
class ModuleDependenciesTest : LinkedGradleTestCase() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var remembering: Job

    override fun setUp() {
        super.setUp()
        remember()
    }

    override fun tearDown() {
        scope.cancel()
        super.tearDown()
    }

    /** What the module map does for as long as it is switched on. */
    private fun remember() {
        remembering = scope.launch(start = CoroutineStart.UNDISPATCHED) { rememberScripts(project) }
        waitUntilRead()
    }

    private fun waitUntilRead() {
        val dependencies = ModuleDependencies.getInstance(project)
        PlatformTestUtil.waitWithEventsDispatching("still reading the scripts", { dependencies.isUpToDate }, 10)
    }

    /** The IDE opens the project again, with what it kept of [sync], and the module map is on from the start. */
    private fun restart(sync: () -> Unit) = whileNobodyIsThere(sync)

    private fun known(): KnownDependencies = inBackground { readAction { moduleDependencies(project) } }

    /** `:a -> :b`, with `(tests)` or `(synced)` after it. */
    private fun dependencies(): List<String> = known().all.map { dependency ->
        "${dependency.from.identityPath} -> ${dependency.to.identityPath}" +
            (if (dependency.isForTests) " (tests)" else "") + if (dependency.isDeclared) "" else " (synced)"
    }.sorted()

    private fun assertDependencies(vararg expected: String) = assertEquals(expected.sorted(), dependencies())

    /** With the module map switched off, or the IDE closed. */
    private fun whileNobodyIsThere(action: () -> Unit) {
        remembering.cancel()
        PlatformTestUtil.waitWithEventsDispatching("still running", { remembering.isCompleted }, 10)
        action()
        remember()
    }

    /** Includes [paths], each with a folder but no script yet. */
    private fun modules(vararg paths: String, name: String = "shop") {
        for (path in paths) fixture.tempDirFixture.findOrCreateDir("sandbox/${dir(path)}")
        write("settings.gradle.kts", "rootProject.name = \"$name\"\n" + paths.joinToString("\n") { "include(\"$it\")" })
    }

    private fun script(path: String, text: String) = write("${dir(path)}/build.gradle.kts", text)

    private fun dir(path: String) = path.trim(':').replace(':', '/')

    /** As Git does it, with the IDE noticing afterwards. */
    private fun writeOutside(path: String, text: String) {
        val file = file(path)
        Files.writeString(Path.of(file.path), text)
        VfsUtil.markDirtyAndRefresh(false, false, false, file)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        PsiDocumentManager.getInstance(project).commitAllDocuments()
    }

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
        modules(":app", ":a", ":b", ":c", ":d", ":e", ":f", ":g", ":h", ":app:child", ":core:design-system", ":core:snake_case")
        script(
            ":app",
            needs(
                "implementation(project(\":a\"))", "api(project(path = \":b\"))", "\"debugImplementation\"(project(\":c\")) { isTransitive = false }",
                "add(\"compileOnly\", project(mapOf(\"path\" to \":d\")))", "if (true) { runtimeOnly(platform(rootProject.project(\":e\"))) }",
                "implementation(project(\"child\"))", "implementation((project(\":g\")))", "implementation(project(\":h\").also { println(it) })", "implementation(projects.core.designSystem)", "implementation(projects.core.snakeCase)",
            ) + "\ndependencies.implementation(project(\":f\"))",
        )
        assertDependencies(
            ":app -> :a", ":app -> :b", ":app -> :c", ":app -> :d", ":app -> :e", ":app -> :f", ":app -> :g", ":app -> :h", ":app -> :app:child",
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

    // Checked against Gradle 9.9.2, which makes these from the names of the projects.
    fun `test accessors for names with several capitals`() {
        val named = listOf(":shared:iOS", ":iOSApp", ":a-b-testing", ":core:UI", ":k-v-store", ":room2-paging", ":x-ray", ":u-i2", ":a-b2-c")
        modules(":app", ":groovy", *named.toTypedArray())
        script(":app", needs(*listOf("shared.ios", "iosApp", "abTesting", "core.ui", "kvStore", "room2Paging", "xRay", "uI2", "aB2C").map { "implementation(projects.$it)" }.toTypedArray()))
        write("groovy/build.gradle", needs(*listOf("shared.IOS", "IOSApp", "ABTesting", "core.UI", "KVStore", "room2Paging", "XRay", "UI2", "AB2C").map { "implementation projects.$it" }.toTypedArray()))
        assertDependencies(*named.flatMap { listOf(":app -> $it", ":groovy -> $it") }.toTypedArray())
    }

    fun `test accessors that start at the root project`() {
        modules(":app", ":groovy", ":core:design-system", name = "tool-belt")
        script(":app", needs("implementation(projects.toolBelt.core.designSystem)"))
        write("groovy/build.gradle", needs("implementation projects.toolBelt.core.designSystem", "implementation projects.toolBelt"))
        assertDependencies(":app -> :core:design-system", ":groovy -> :core:design-system", ":groovy -> :")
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
        modules(":app", ":a", ":b", ":c", ":d", ":latest", ":both", ":first")
        script(
            ":app",
            needs(
                "testImplementation(project(\":a\"))", "androidTestImplementation(project(\":b\"))", "testFixturesApi(project(\":c\"))",
                "latestImplementation(project(\":latest\"))", "testImplementation(project(\":both\"))", "implementation(project(\":both\"))",
                "api(project(\":first\"))", "testApi(project(\":first\"))",
            ) + "\ntesting { suites { register<JvmTestSuite>(\"checks\") { dependencies { implementation(project(\":d\")) } } } }",
        )
        assertDependencies(
            ":app -> :a (tests)", ":app -> :b (tests)", ":app -> :c (tests)", ":app -> :d (tests)", ":app -> :latest", ":app -> :both", ":app -> :first",
        )
    }

    fun `test only the name of a source set says what a block is for`() {
        modules(":app", ":a")
        script(":app", "plugins.withId(\"test-conventions\") { dependencies { implementation(project(\":a\")) } }")
        assertDependencies(":app -> :a")
    }

    fun `test a source set for tests with a name of its own`() {
        modules(":app", ":driver", ":bench")
        script(":app", needs("\"smokeImplementation\"(project(\":driver\"))", "\"jmhImplementation\"(project(\":bench\"))"))
        assertDependencies(":app -> :driver", ":app -> :bench")
        syncAll(
            SyncedModule(
                ":app", "app",
                sourceSets = listOf(
                    SyncedSourceSet("main"), SyncedSourceSet("smoke", listOf(":driver:main", ":app:main"), isTestSuite = true), SyncedSourceSet("jmh", listOf(":bench:main", ":app:main")),
                ),
            ),
            synced(":driver"), synced(":bench"),
        )
        assertDependencies(":app -> :driver (tests)", ":app -> :bench")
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
        write(
            "build.gradle",
            "project(':app') { dependencies { implementation project(':a') } }\nrootProject.dependencies { implementation project(':app') }\n" +
                "subprojects { dependencies { implementation project(':b') } }\nconfigure(subprojects) { dependencies { api project(':b') } }",
        )
        // What the last two end up doing is for the sync to say.
        assertDependencies(":app -> :a", ": -> :app")
        script(":b", "rootProject.dependencies { \"implementation\"(project(\":b\")) }\nrootProject { dependencies { \"api\"(project(\":a\")) } }\nconfigure<JavaPluginExtension> { dependencies { implementation(project(\":a\")) } }")
        assertDependencies(":app -> :a", ": -> :app", ": -> :a", ": -> :b", ":b -> :a")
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

    fun `test what a module can get to another way has no arrow, even if a plugin adds it`() {
        modules(":app", ":feature", ":analytics")
        script(":app", needs("implementation(project(\":feature\"))"))
        // A plugin adds :analytics to both, and that looks just like :app getting it from :feature.
        syncAll(synced(":app", main = listOf(":feature", ":analytics")), synced(":feature", main = listOf(":analytics")), synced(":analytics"))
        assertDependencies(":app -> :feature", ":feature -> :analytics (synced)")
    }

    // From real syncs, where each of these has :inner or :common among what its code can use.
    fun `test no arrow is made up for what comes through another module`() {
        modules(":lib", ":inner", ":kit", ":pub", ":common", ":default", ":runtime", ":artifact", ":both", ":classic", ":shared", ":phone")
        script(":lib", needs("implementation(project(\":inner\"))", "testImplementation(project(\":kit\"))"))
        script(":pub", "dependencies { listOf(\":common\").forEach { add(\"api\", project(it)) } }\n" + needs("implementation(project(\":common\"))"))
        script(":default", needs("implementation(project(path = \":lib\", configuration = \"default\"))"))
        script(":runtime", needs("implementation(project(\":lib\", \"runtimeElements\"))"))
        script(":artifact", needs("testImplementation(project(path = \":lib\", configuration = \"testArtifacts\"))"))
        script(":both", needs("implementation(project(\":pub\"))"))
        script(":classic", "val intTest by sourceSets.creating { compileClasspath += configurations.testRuntimeClasspath.get() }\n" + needs("testImplementation(project(\":lib\"))"))
        write("shared/build.gradle.kts", "kotlin { sourceSets { commonMain.dependencies { implementation(project(\":common\")) } } }")
        write("phone/build.gradle.kts", "kotlin { sourceSets { commonMain.dependencies { implementation(project(\":shared\")) } } }")
        fun multiplatform(path: String, common: List<String>, native: List<String>) =
            SyncedModule(path, dir(path), sourceSets = listOf(SyncedSourceSet("commonMain", common), SyncedSourceSet("iosMain", common + native)))
        syncAll(
            synced(":lib", main = listOf(":inner"), test = listOf(":kit")), synced(":inner"), synced(":kit"), synced(":pub", main = listOf(":common")), synced(":common"),
            synced(":default", main = listOf(":lib", ":inner")), synced(":runtime", main = listOf(":lib", ":inner")),
            SyncedModule(":artifact", "artifact", sourceSets = listOf(SyncedSourceSet("main"), SyncedSourceSet("test", listOf(":lib:test", ":inner:main", ":kit:main"), isTestSuite = true))),
            synced(":both", main = listOf(":pub", ":common")),
            SyncedModule(
                ":classic", "classic",
                sourceSets = listOf(SyncedSourceSet("main"), SyncedSourceSet("test", listOf(":lib:main", ":inner:main"), isTestSuite = true), SyncedSourceSet("intTest", listOf(":lib:main", ":inner:main"), isTestSuite = true)),
            ),
            multiplatform(":shared", listOf(":common:main"), emptyList()), multiplatform(":phone", listOf(":shared:commonMain"), listOf(":shared:iosMain", ":common:main")),
        )
        assertDependencies(
            ":lib -> :inner", ":lib -> :kit (tests)", ":pub -> :common", ":default -> :lib", ":runtime -> :lib", ":artifact -> :lib (tests)", ":both -> :pub",
            ":classic -> :lib (tests)", ":shared -> :common", ":phone -> :shared",
        )
        assertFalse(known().isIncomplete)
    }

    fun `test an IDE that has no module for each source set`() {
        modules(":app", ":core", ":fakes", ":clock")
        fun module(path: String, vararg uses: Pair<String, DependencyScope>) = SyncedModule(path, dir(path), dependsOn = uses.toMap())
        syncAll(
            module(":app", ":core" to DependencyScope.COMPILE, ":fakes" to DependencyScope.TEST, ":clock" to DependencyScope.COMPILE),
            module(":core", ":clock" to DependencyScope.COMPILE), module(":fakes"), module(":clock"),
        )
        assertDependencies(":app -> :core (synced)", ":app -> :fakes (tests) (synced)", ":core -> :clock (synced)")
    }

    fun `test a project opened through a symlink`() {
        modules(":app", ":a", ":b")
        script(":app", needs("implementation(project(\":a\"))"))
        val opened = symlink("opened")
        link(opened)
        // Gradle may report the folder by either path.
        for (root in listOf(rootPath, opened)) {
            sync(SyncedModule(":", ""), synced(":app", main = listOf(":a", ":b")), synced(":a"), synced(":b"), root = root, linked = opened)
            assertDependencies(":app -> :a", ":app -> :b (synced)")
        }
    }

    fun `test a sync of one linked project doesn't forget what another one's scripts said`() {
        for (name in listOf("one", "two")) {
            write("$name/settings.gradle.kts", "include(\":app\", \":a\")")
            write("$name/app/build.gradle.kts", needs("implementation(project(\":a\"))"))
            write("$name/a/build.gradle.kts")
        }
        val (one, two) = listOf("$rootPath/one", "$rootPath/two")
        link(one, two)
        fun syncIt(root: String) = sync(SyncedModule(":", ""), synced(":app", main = listOf(":a")), synced(":a"), root = root)
        syncIt(one)
        syncIt(two)
        // The next one fails, and leaves the last good model of `one` behind.
        syncAndFail(one)
        save("one/app/build.gradle.kts", "")
        syncIt(two)
        assertDependencies(":app -> :a")
    }

    fun `test a chain that only the sync knows is a chain`() {
        modules(":a", ":b", ":c", ":d")
        syncAll(synced(":a", main = listOf(":d", ":c", ":b")), synced(":b", main = listOf(":d", ":c")), synced(":c", main = listOf(":d")), synced(":d"))
        assertDependencies(":a -> :b (synced)", ":b -> :c (synced)", ":c -> :d (synced)")
    }

    fun `test the tests of a module have what the module has, and that is no news`() {
        modules(":app", ":core", ":fakes", ":clock", ":plain")
        script(":app", needs("implementation(project(\":core\"))"))
        script(":fakes", needs("api(project(\":clock\"))"))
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
                sourceSets = listOf(SyncedSourceSet("main"), SyncedSourceSet("unitTest", listOf(":app:main", ":core:testFixtures", ":core:main") + ":plain:main", isTestSuite = true)),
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

    fun `test a branch switch after a restart, before anyone looked`() {
        shop()
        restart { syncedShop(isNew = false) }
        writeOutside("feature/build.gradle.kts", "// Another branch")
        assertDependencies(":app -> :feature", ":feature -> :analytics (synced)", ":analytics -> :logging")
        // An edit after that changes nothing about what it said at the sync.
        val document = FileDocumentManager.getInstance().getDocument(file("feature/build.gradle.kts"))!!
        WriteCommandAction.runWriteCommandAction(project) { document.setText("// Edited") }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        assertDependencies(":app -> :feature", ":feature -> :analytics (synced)", ":analytics -> :logging")
        assertFalse(known().isIncomplete)
    }

    fun `test another branch and back, and a changed root script, change nothing`() {
        shop()
        write("build.gradle.kts", "// Root")
        restart { syncedShop(isNew = false) }
        val before = dependencies()
        val texts = listOf("build.gradle.kts", "feature/build.gradle.kts", "app/build.gradle.kts").associateWith { Files.readString(Path.of(rootPath, it)) }
        writeOutside("build.gradle.kts", "// Another root")
        assertEquals(before, dependencies())
        for (path in texts.keys) writeOutside(path, "// Another branch")
        assertDependencies(":feature -> :analytics (synced)", ":analytics -> :logging")
        for ((path, text) in texts) writeOutside(path, text)
        assertEquals(before, dependencies())
        assertFalse(known().isIncomplete)
    }

    fun `test the sync that the IDE kept can come after it has started to listen`() {
        shop()
        syncedShop(isNew = false)
        // As it does once the project is open.
        GradleChanges.changed(project)
        waitUntilRead()
        writeOutside("feature/build.gradle.kts", "// Another branch")
        assertDependencies(":app -> :feature", ":feature -> :analytics (synced)", ":analytics -> :logging")
    }

    fun `test a script that changed while no one was there says nothing about what plugins add`() {
        shop()
        restart {
            syncedShop(isNew = false)
            save("feature/build.gradle.kts", needs("implementation(project(\":core\"))") + "\n// Later")
        }
        // What it said is gone, so the arrow to :analytics could be one that someone has removed.
        assertDependencies(":app -> :feature", ":feature -> :core", ":analytics -> :logging")
        assertTrue(known().isIncomplete)
        syncedShop()
        assertDependencies(":app -> :feature", ":feature -> :core", ":feature -> :analytics (synced)", ":analytics -> :logging")
        assertFalse(known().isIncomplete)
    }

    fun `test a script that changed before the IDE has noticed`() {
        shop()
        restart {
            syncedShop(isNew = false)
            Files.writeString(Path.of(rootPath, "app/build.gradle.kts"), "// Another branch")
        }
        VfsUtil.markDirtyAndRefresh(false, false, false, file("app/build.gradle.kts"))
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        // Read too early it would seem to have said this all along, and :feature would seem to come from a plugin.
        assertDependencies(":feature -> :core", ":feature -> :analytics (synced)", ":analytics -> :logging")
        assertTrue(known().isIncomplete)
    }

    fun `test nothing is held back if the script says it all itself`() {
        shop()
        restart {
            syncedShop(isNew = false)
            save("app/build.gradle.kts", needs("implementation(project(\":feature\"))") + "\n// Later")
        }
        assertDependencies(":app -> :feature", ":feature -> :core", ":feature -> :analytics (synced)", ":analytics -> :logging")
        assertFalse(known().isIncomplete)
    }

    fun `test the same for the script of a parent, which can add things to every module`() {
        shop()
        write("build.gradle.kts", "subprojects { }")
        restart {
            syncedShop(isNew = false)
            save("build.gradle.kts", "")
        }
        assertDependencies(":app -> :feature", ":feature -> :core", ":analytics -> :logging")
        assertTrue(known().isIncomplete)
    }

    fun `test switched off it keeps nothing, and on again it knows what it can`() {
        shop()
        whileNobodyIsThere {
            syncedShop()
            save("feature/build.gradle.kts", needs("implementation(project(\":core\"))") + "\n// Later")
        }
        assertDependencies(":app -> :feature", ":feature -> :core", ":analytics -> :logging")
        // The others haven't changed, so from now on it knows.
        save("app/build.gradle.kts", "")
        assertDependencies(":feature -> :core", ":analytics -> :logging")
    }

    fun `test only the scripts of the project are kept`() {
        fixture.addFileToProject("elsewhere/build.gradle.kts", needs("implementation(project(\":a\"))"))
        write("samples/build.gradle.kts")
        shop()
        syncedShop()
        assertEquals(3, ModuleDependencies.getInstance(project).remembered)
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

    fun `test the other ways a parent can add one to every module, removed there`() {
        modules(":app", ":a", ":b")
        val ways = listOf(
            "configure(subprojects) { dependencies { implementation project(':b') } }", "subprojects.each { p -> p.dependencies.add('implementation', p.project(':b')) }",
            "subprojects.findAll { it.name != 'b' }.forEach { it.dependencies { implementation project(':b') } }",
        )
        write("build.gradle")
        for (way in ways) {
            save("build.gradle", way)
            syncAll(synced(":app", main = listOf(":b")), synced(":a", main = listOf(":b")), synced(":b"))
            assertDependencies(":app -> :b (synced)", ":a -> :b (synced)")
            save("build.gradle", "")
            assertEquals(way, emptyList<String>(), dependencies())
        }
    }

    fun `test a line taken out leaves what a plugin adds for another reason`() {
        modules(":app", ":core", ":a", ":b")
        write("build.gradle", "subprojects { dependencies { testImplementation project(':b') } }")
        script(":app", "evaluationDependsOn(\":a\")\n" + needs("testImplementation(project(\":core\"))"))
        syncAll(synced(":app", main = listOf(":core", ":a", ":b")), synced(":core"), synced(":a"), synced(":b"))
        val added = arrayOf(":app -> :core (synced)", ":app -> :a (synced)", ":app -> :b (synced)")
        assertDependencies(*added)
        save("app/build.gradle.kts", "")
        save("build.gradle", "")
        assertDependencies(*added)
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
