package nz.adjmunro.toolbelt.gradlefiles

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.DumbModeTestUtils
import java.nio.file.Files
import java.nio.file.Path

/** What is in the list, for all the ways a project can be laid out. */
class GradleFilesReaderTest : GradleFilesTestCase() {
    private val compositeModules = arrayOf(
        SyncedModule(":", "", name = "shop"),
        SyncedModule(":app", "app"),
        SyncedModule(":feature", "feature"),
        SyncedModule(":feature:login", "feature/login"),
        SyncedModule(":", "build-logic", identity = ":build-logic"),
        SyncedModule(":app", "build-logic/app", identity = ":build-logic:app"),
        SyncedModule(":", "buildSrc", identity = ":buildSrc"),
    )

    private fun writeComposite() {
        write(
            "settings.gradle.kts",
            """
            pluginManagement { includeBuild("build-logic") }
            rootProject.name = "shop"
            include(":app", ":feature:login")
            """,
        )
        write("build.gradle.kts")
        write("gradle.properties")
        write("local.properties")
        write("gradle/other.versions.toml")
        write("gradle/libs.versions.toml")
        write("gradle/wrapper/gradle-wrapper.properties")
        write("gradle/gradle-daemon-jvm.properties")
        write("app/build.gradle.kts")
        write("app/proguard.pro")
        write("feature/login/build.gradle")
        write(
            "build-logic/settings.gradle.kts",
            """
            dependencyResolutionManagement { versionCatalogs { create("libs") { from(files("../gradle/libs.versions.toml")) } } }
            rootProject.name = "conventions"
            include(":app")
            """,
        )
        write("build-logic/app/build.gradle.kts")
        write("build-logic/app/src/main/kotlin/shop.android.gradle.kts")
        write("buildSrc/build.gradle.kts")
    }

    private val composite = """
        # shop
        settings.gradle.kts
        libs.versions.toml | gradle
        other.versions.toml | gradle
        shop | root  build.gradle.kts
        gradle.properties
        local.properties
        gradle-wrapper.properties | gradle/wrapper
        gradle-daemon-jvm.properties | gradle
        :app | build.gradle.kts
        :feature:login | build.gradle
        # build-logic
        settings.gradle.kts
        :app | build.gradle.kts
        shop.android | shop.android.gradle.kts
        # buildSrc
        buildSrc | root  build.gradle.kts
    """

    fun `test the main build comes first, then the builds it includes and buildSrc`() {
        writeComposite()
        assertListed(composite)
    }

    fun `test a sync changes nothing that the scripts already said`() {
        writeComposite()
        sync(*compositeModules)
        assertListed(composite)
    }

    fun `test it works while the IDE is indexing`() {
        writeComposite()
        DumbModeTestUtils.runInDumbModeSynchronously(project) { assertListed(composite) }
    }

    fun `test the root script has the name of the project, wherever that comes from`() {
        write("settings.gradle", "rootProject.name = 'groovy-shop'")
        write("build.gradle")
        assertListed("# groovy-shop\nsettings.gradle\ngroovy-shop | root  build.gradle")
        assertEquals(":", read().single().files.last().modulePath)

        save("settings.gradle", "rootProject.name = nameFrom(git)")
        assertListed("# sandbox\nsettings.gradle\nsandbox | root  build.gradle")

        sync(SyncedModule(":", "", name = "from-git"))
        assertListed("# from-git\nsettings.gradle\nfrom-git | root  build.gradle")
    }

    fun `test an included build is headed by its folder and its root script by its project`() {
        write("settings.gradle.kts", "includeBuild(\"tools/logic\")")
        write("tools/logic/settings.gradle.kts", "rootProject.name = \"conventions\"")
        write("tools/logic/build.gradle.kts")
        write("tools/logic/buildSrc/build.gradle.kts")
        assertListed(
            """
            # sandbox
            settings.gradle.kts
            # logic | tools/logic
            settings.gradle.kts
            conventions | root  build.gradle.kts
            # buildSrc | tools/logic/buildSrc
            buildSrc | root  build.gradle.kts
            """,
        )
    }

    fun `test modules are sorted by path, and one without a build script is left out`() {
        write("settings.gradle.kts", """include(":lib10", ":lib2", ":feature-api", ":feature:login", ":empty")""")
        for (dir in listOf("lib10", "lib2", "feature-api", "feature/login", "feature")) write("$dir/build.gradle.kts")
        write("empty/readme.md")
        assertModules(":feature", ":feature:login", ":feature-api", ":lib2", ":lib10")
    }

    fun `test a module outside the folder of its build`() {
        fixture.addFileToProject("elsewhere/shared/build.gradle.kts", "")
        write("settings.gradle.kts", "include(\":shared\")\nproject(\":shared\").projectDir = file(\"../elsewhere/shared\")")
        assertModules(":shared")
        assertEquals("$rootPath/../elsewhere/shared/build.gradle.kts".let(FileUtil::toCanonicalPath), read().single().files.last().path)
    }

    fun `test custom build file names, written out or worked out`() {
        write(
            "settings.gradle.kts",
            """
            include(":named", ":computed", ":odd", ":other")
            project(":other").projectDir = file("elsewhere")
            project(":named").buildFileName = "special.kts"
            rootProject.children.forEach { it.buildFileName = scriptNameFor(it) }
            """,
        )
        write("named/special.kts")
        write("computed/computed.gradle.kts")
        write("computed/helpers.gradle.kts")
        write("odd/the-odd-one.gradle")
        // One named after the project, and one after its folder.
        write("elsewhere/other.gradle.kts")
        write("elsewhere/elsewhere.gradle.kts")
        assertListed(
            """
            # sandbox
            settings.gradle.kts
            :computed | computed.gradle.kts
            :named | special.kts
            :odd | the-odd-one.gradle
            :other | other.gradle.kts
            """,
        )
    }

    fun `test modules that the settings script includes in code are guessed until a sync says`() {
        write("settings.gradle.kts", "File(\"libs\").listFiles().forEach { include(\":libs:\" + it.name) }")
        write("libs/one/build.gradle.kts")
        write("libs/two/build.gradle")
        write("samples/build.gradle")
        // None of these can be a module.
        write("standalone/settings.gradle")
        write("standalone/build.gradle")
        write("standalone/app/build.gradle")
        write("libs/one/src/test/resources/project/build.gradle")
        write("libs/one/build/generated/build.gradle")
        assertModules(":libs:one", ":libs:two", ":samples")

        sync(SyncedModule(":", ""), SyncedModule(":libs", "libs"), SyncedModule(":libs:one", "libs/one"), SyncedModule(":libs:two", "libs/two"))
        assertModules(":libs:one", ":libs:two")
    }

    fun `test an edit to the settings script counts before a sync, and before it is saved`() {
        write("settings.gradle.kts", """include(":one", ":two")""")
        for (name in listOf("one", "two", "three", "plugin")) write("$name/build.gradle.kts")
        // A settings plugin has added a module that the script knows nothing about.
        sync(SyncedModule(":", ""), SyncedModule(":one", "one"), SyncedModule(":two", "two"), SyncedModule(":plugin", "plugin"))
        assertModules(":one", ":plugin", ":two")

        val document = FileDocumentManager.getInstance().getDocument(file("settings.gradle.kts"))!!
        WriteCommandAction.runWriteCommandAction(project) { document.setText("""include(":one", ":three")""") }
        assertModules(":one", ":plugin", ":three")

        WriteCommandAction.runWriteCommandAction(project) { document.setText("""include(":one", ":two")""") }
        assertModules(":one", ":plugin", ":two")
    }

    fun `test an included build taken out of the settings script goes before a sync`() {
        writeComposite()
        sync(*compositeModules)
        listed()
        save("settings.gradle.kts", """include(":app", ":feature:login")""")
        assertEquals(listOf("shop", "buildSrc"), read().map { it.name })
    }

    fun `test a build that only the sync knows about`() {
        write("settings.gradle.kts", "file(\"plugins\").listFiles().forEach { includeBuild(it) }")
        write("plugins/lint/build.gradle.kts")
        assertEquals(listOf("sandbox"), read().map { it.name })

        sync(SyncedModule(":", ""), SyncedModule(":", "plugins/lint", identity = ":lint"))
        assertListed("# sandbox\nsettings.gradle.kts\n# lint | plugins/lint\nlint | root  build.gradle.kts")
    }

    fun `test precompiled plugins have the ID that Gradle gives them`() {
        write("settings.gradle.kts", "include(\":app\", \":plugins\")")
        write("plugins/build.gradle.kts", "plugins { `kotlin-dsl` }")
        write("plugins/src/main/kotlin/shop.library.gradle.kts")
        write("plugins/src/main/kotlin/nz/shop/android.gradle.kts", "@file:Suppress(\"unused\")\n\npackage nz.shop\n\nplugins { java }")
        write("plugins/src/main/kotlin/shop.repos.settings.gradle.kts")
        write("plugins/src/main/groovy/nested/shop.java.gradle")
        write("plugins/src/main/kotlin/Helpers.kt")
        write("plugins/src/test/resources/test.gradle.kts")
        write("app/build.gradle.kts")
        write("app/src/main/kotlin/not-a-plugin.gradle.kts")
        assertListed(
            """
            # sandbox
            settings.gradle.kts
            :app | build.gradle.kts
            :plugins | build.gradle.kts
            nz.shop.android | android.gradle.kts
            shop.java | shop.java.gradle
            shop.library | shop.library.gradle.kts
            shop.repos | shop.repos.settings.gradle.kts
            """,
        )
    }

    fun `test scripts that others apply`() {
        write("settings.gradle", "include ':app', ':lib'\napply from: 'gradle/repos.gradle'")
        write("build.gradle", "apply from: \"\$rootDir/gradle/versions.gradle\"\napply from: 'https://example.com/remote.gradle'")
        write("app/build.gradle", "apply from: rootProject.file('config/lint.gradle')\napply { from 'signing.gradle' }")
        write("lib/build.gradle.kts", "apply(from = \"\${rootDir}/config/publish.gradle.kts\")\napply(mapOf(\"from\" to \"local.gradle.kts\"))")
        write("gradle/repos.gradle")
        write("gradle/versions.gradle", "apply from: 'more.gradle'")
        write("gradle/more.gradle")
        write("gradle/unused.gradle")
        write("config/lint.gradle")
        write("config/publish.gradle.kts", "copySpec.apply { from(\"assets\") }")
        write("app/signing.gradle")
        write("lib/local.gradle.kts")
        assertListed(
            """
            # sandbox
            settings.gradle
            sandbox | root  build.gradle
            :app | build.gradle
            :lib | build.gradle.kts
            lint.gradle | config
            local.gradle.kts | lib
            more.gradle | gradle
            publish.gradle.kts | config
            repos.gradle | gradle
            signing.gradle | app
            versions.gradle | gradle
            """,
        )
    }

    fun `test a script applied in a way we can't read brings in the ones in the gradle folder`() {
        write("settings.gradle.kts")
        write("build.gradle.kts", "apply(from = scriptFor(\"lint\"))")
        write("gradle/lint.gradle.kts")
        write("tools/other.gradle.kts")
        assertListed("# sandbox\nsettings.gradle.kts\nsandbox | root  build.gradle.kts\nlint.gradle.kts | gradle")
    }

    fun `test a generated script is left out even if it is applied`() {
        write("settings.gradle.kts", "include(\":app\")")
        write("app/build.gradle.kts", "apply(from = \"build/generated/versions.gradle\")")
        write("app/build/generated/versions.gradle")
        assertListed("# sandbox\nsettings.gradle.kts\n:app | build.gradle.kts")
    }

    fun `test nothing is lost while the whole project is excluded, as Android Studio has it before a sync`() {
        write("settings.gradle.kts", "listOf(\":app\").forEach { include(it) }")
        write("app/build.gradle.kts", "apply(from = rootProject.file(\"gradle/lint.gradle.kts\"))")
        write("gradle/lint.gradle.kts")
        val module = ModuleManager.getInstance(project).modules.single()
        ModuleRootModificationUtil.updateExcludedFolders(module, file("app").parent.parent, emptyList(), listOf(file("app").parent.url))
        assertTrue(ProjectFileIndex.getInstance(project).isExcluded(file("gradle/lint.gradle.kts")))
        assertListed("# sandbox\nsettings.gradle.kts\n:app | build.gradle.kts\nlint.gradle.kts | gradle")
    }

    fun `test a plugin of an included build applies scripts of the main build`() {
        write("settings.gradle.kts", "includeBuild(\"logic\")")
        write("config/lint.gradle.kts")
        write("logic/build.gradle.kts")
        write("logic/src/main/kotlin/lint.gradle.kts", "apply(from = rootProject.file(\"config/lint.gradle.kts\"))")
        assertListed(
            """
            # sandbox
            settings.gradle.kts
            lint.gradle.kts | config
            # logic
            logic | root  build.gradle.kts
            lint | lint.gradle.kts
            """,
        )
    }

    fun `test version catalogues with a name or a place of their own`() {
        fixture.addFileToProject("shared/deps.toml", "")
        write("settings.gradle", "dependencyResolutionManagement { versionCatalogs { libs { from(files('../shared/deps.toml')) } } }")
        write("gradle/tools.versions.toml")
        write("gradle/notes.toml")
        assertListed("# sandbox\nsettings.gradle\ntools.versions.toml | gradle\ndeps.toml | ../shared")
    }

    fun `test several linked projects, one of them inside the other`() {
        write("settings.gradle.kts", "include(\":app\")")
        write("app/build.gradle.kts")
        write("tools/settings.gradle", "include ':app'")
        write("tools/app/build.gradle")
        link("$rootPath/tools", rootPath)
        assertEquals(listOf("sandbox", "tools"), read().map { it.name })
        assertModules(":app", ":app")

        sync(SyncedModule(":", ""), SyncedModule(":app", "app"))
        sync(SyncedModule(":", ""), SyncedModule(":app", "app"), root = "$rootPath/tools")
        assertModules(":app", ":app")
    }

    fun `test a file is only listed once`() {
        write("settings.gradle.kts", "includeBuild(\"tools\")\ninclude(\":tools\", \":same\")\nproject(\":same\").projectDir = rootDir")
        write("build.gradle.kts", "apply(from = \"tools/build.gradle.kts\")")
        write("tools/build.gradle.kts")
        assertListed("# sandbox\nsettings.gradle.kts\nsandbox | root  build.gradle.kts\n# tools\ntools | root  build.gradle.kts")
    }

    fun `test a project opened through a symlink lists every file once`() {
        write("settings.gradle.kts", "rootProject.name = \"shop\"\nincludeBuild(\"logic\")\ninclude(\":app\")")
        write("app/build.gradle.kts", "apply(from = \"$rootPath/gradle/lint.gradle.kts\")\napply(from = rootProject.file(\"gradle/lint.gradle.kts\"))")
        write("gradle/lint.gradle.kts")
        write("logic/build.gradle.kts")
        val opened = symlink("opened")
        link(opened)
        val expected = """
            # shop
            settings.gradle.kts
            :app | build.gradle.kts
            lint.gradle.kts | gradle
            # logic
            logic | root  build.gradle.kts
        """
        assertListed(expected)
        sync(SyncedModule(":", ""), SyncedModule(":app", "app"), SyncedModule(":", "logic", identity = ":logic"), linked = opened)
        assertListed(expected)
        assertEquals(emptyList<String>(), read().flatMap { it.files }.map { it.path }.filterNot { it.startsWith("$opened/") })
    }

    fun `test a module folder that two builds share is listed once, in the first`() {
        write("settings.gradle.kts", "includeBuild(\"tools\")\ninclude(\":lib\")\nproject(\":lib\").projectDir = file(\"tools/lib\")")
        write("tools/settings.gradle.kts", "include(\":lib\")")
        write("tools/lib/build.gradle.kts")
        assertListed("# sandbox\nsettings.gradle.kts\n:lib | build.gradle.kts\n# tools\nsettings.gradle.kts")
    }

    fun `test two modules that share a folder through a symlink are still two`() {
        write("settings.gradle.kts", "include(\":real\", \":alias\")")
        write("real/build.gradle.kts")
        val link = Files.createSymbolicLink(Path.of(rootPath, "alias"), Path.of(rootPath, "real"))
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(link)
        assertModules(":alias", ":real")
    }

    fun `test a linked folder that has gone`() {
        write("settings.gradle.kts")
        link(rootPath, "$rootPath/gone")
        assertListed("# sandbox\nsettings.gradle.kts")
    }
}
