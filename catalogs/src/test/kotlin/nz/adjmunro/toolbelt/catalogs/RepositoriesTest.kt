package nz.adjmunro.toolbelt.catalogs

import com.intellij.openapi.util.io.FileUtil
import junit.framework.TestCase
import java.nio.file.Files

/** How scripts are read, and which repositories follow for an artefact. Pure logic, no requests. */
class RepositoriesTest : TestCase() {
    private val central = PublicRepositories.CENTRAL_URL
    private val google = PublicRepositories.GOOGLE_URL
    private val portal = PublicRepositories.PLUGIN_PORTAL_URL
    private val corp = "https://maven.corp.example/releases/"

    override fun setUp() {
        super.setUp()
        LocalMaven.home = FileUtil.createTempDirectory("m2", null).toPath()
    }

    override fun tearDown() {
        LocalMaven.home = null
        super.tearDown()
    }

    private fun settings(repositories: String) =
        RepositoryScripts.settings("dependencyResolutionManagement { repositories { $repositories } }")

    private fun addresses(repositories: String) = settings(repositories).dependencies.map { it.url }

    private fun plan(repositories: String, coordinate: String): List<String?> {
        val (group, name) = coordinate.split(":")
        return LookupPlan.of(Coordinate(group, name), settings(repositories).dependencies).map { it.url }
    }

    fun `test reads Kotlin and Groovy settings in order`() {
        val kotlin = """
            pluginManagement { repositories { maven("https://plugins.corp.example"); gradlePluginPortal() } }
            plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }
            // repositories { maven("https://comment.example") }
            dependencyResolutionManagement {
                repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
                repositories {
                    mavenCentral()
                    google()
                    maven { url = uri("$corp") }
                    maven(url = "https://named.example/m2/") { name = "Named" }
                }
            }
            """
        val groovy = """
            pluginManagement { repositories { maven { url 'https://plugins.corp.example' }; gradlePluginPortal() } }
            plugins { id 'org.gradle.toolchains.foojay-resolver-convention' version '1.0.0' apply false }
            /* repositories { maven { url 'https://comment.example' } } */
            dependencyResolutionManagement {
                repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
                repositories {
                    mavenCentral()
                    google()
                    maven { url "$corp" }
                    maven {
                        name = 'Named'
                        url = uri('https://named.example/m2')
                    }
                }
            }
            """
        for (script in listOf(kotlin, groovy)) {
            val found = RepositoryScripts.settings(script)
            assertEquals(listOf(central, google, corp, "https://named.example/m2/"), found.dependencies.map { it.url })
            assertEquals(listOf("https://plugins.corp.example/", portal), found.plugins?.map { it.url })
            assertTrue(found.overridesProjects)
            assertFalse(found.hidesSome)
        }
        val dotted = RepositoryScripts.settings("settings.dependencyResolutionManagement.repositories { google() }")
        assertEquals(listOf(google), dotted.dependencies.map { it.url })
        assertFalse(dotted.hidesSome)
        assertFalse("the default lets projects declare their own", dotted.overridesProjects)
        assertNull(dotted.plugins)
    }

    fun `test notices when repositories may come from out of sight`() {
        for (script in listOf(
            "plugins { id(\"com.corp.conventions\") version \"1\" }", "plugins { alias(corp) }", "apply(from = \"repos.gradle.kts\")",
            "apply plugin: 'com.corp.repos'", "if (ci) { dependencyResolutionManagement { repositories { google() } } }",
            "gradle.beforeProject { repositories { google() } }", "dependencyResolutionManagement { repositories(corpRepositories) }",
            "dependencyResolutionManagement.repositories.maven(\"$corp\")", "fun setup(handler: RepositoryHandler) = handler.repositories()",
        )) assertTrue(script, RepositoryScripts.settings(script).hidesSome)
    }

    fun `test an unreadable mode counts as the default`() {
        val script = "dependencyResolutionManagement { repositoriesMode.set(if (ci) RepositoriesMode.PREFER_PROJECT else RepositoriesMode.PREFER_SETTINGS) }"
        assertFalse(RepositoryScripts.settings(script).overridesProjects)
    }

    fun `test cleans an address or refuses it`() {
        val expected = mapOf(
            "https://me:secret@maven.corp.example/releases" to corp,
            "https://me@corp.com:s3cret@maven.corp.example/releases/" to corp,
            "HTTPS://Maven.Corp.Example/releases" to corp,
            "https://repo1.maven.org/maven2" to central,
            "https://maven.google.com" to google,
            "http://127.0.0.1:8080/m2" to "http://127.0.0.1:8080/m2/",
            "https://h.example/m2?token=abc" to null,
            "https://h.example/m2#x" to null,
            "https://me:pa/ss@h.example/m2" to null,
            "https://me:12/ss@h.example/m2" to null,
            "https://h.example\\@evil.example/m2" to null,
            "http://h.example:99999/m2" to null, "http://h.example:-5/m2" to null, "http://h.example:80 80/m2" to null,
            "http://" to null, "http://[::1/m2" to null, "https://h.example/{x}/" to null, "file:///tmp/m2" to null, "ftp://h.example/" to null,
        )
        for ((raw, clean) in expected) assertEquals(raw, clean, RepositoryAddress.clean(raw))
    }

    fun `test reads the usual ways to write an address`() {
        for (script in listOf(
            "maven(\"$corp\")", "maven { setUrl(\"$corp\") }", "maven { name = \"https://no.example\"; url = uri(\"$corp\") }",
            "maven { url = java.net.URI(\"$corp\") }", "maven { url = URI.create(\"$corp\") }", "maven { this.url = uri(\"$corp\") }",
            "maven { url = \"$corp\".toURI() }", "maven(\"$corp\") { credentials { username = \"https://u.example\"; password = \"p\" } }",
        )) assertEquals(script, listOf(corp), addresses(script))
    }

    fun `test anything unclear is an unknown repository, and nothing after it is asked`() {
        val dollar = "$"
        for (script in listOf(
            "if (x) { maven(\"$corp\") }", "if (x) { google() } else { maven(\"$corp\") }", "corpRepo()", "maven(corpUrl)", "maven { }",
            "maven { url = uri(\"https://corp.example/\" + path) }", "maven(\"https://${dollar}host/m2\")", "maven { url = uri(\"${dollar}{base}/m2\") }",
            "maven { url = uri(System.getenv(\"X\") ?: \"https://d.example\") }", "maven { if (x) { url = uri(\"$corp\") } }",
            "maven { url = uri(\"file:///m2\") }", "ivy { url = uri(\"$corp\") }", "flatDir { dirs(\"libs\") }", "google { url = uri(\"$corp\") }",
            "mavenCentral().content { includeGroup(\"a\") }", "maven(\"$corp\") { artifactUrls(\"https://other.example\") }",
        )) {
            // How many unknown ones it counts as doesn't matter.
            assertEquals(script, listOf(google, null, central), addresses("google(); $script; mavenCentral()").distinct())
        }
    }

    fun `test a block that is rewritten later can't be relied on`() {
        for (script in listOf("clear()", "all { content { excludeGroup(\"com.corp\") } }", "configureEach { }", "withType<MavenArtifactRepository> { }")) {
            assertEquals(script, listOf(null), addresses("mavenCentral(); $script; maven(\"$corp\")"))
        }
    }

    fun `test repositories are asked in the order they are declared`() {
        assertEquals(listOf(corp, central, google), plan("maven(\"$corp\"); mavenCentral(); google()", "androidx.core:core"))
        assertEquals(listOf(central, corp), plan("mavenCentral(); maven(\"$corp\")", "com.corp:lib"))
        assertEquals(emptyList<String?>(), plan("", "a:b"))
    }

    fun `test a filter keeps other groups away`() {
        val script = "maven(\"$corp\") { content { includeGroup(\"com.corp\") } }; google { content { includeGroupByRegex(\"androidx.*\") } }; mavenCentral()"
        assertEquals(listOf(central), plan(script, "com.squareup.okio:okio"))
        assertEquals(listOf(google, central), plan(script, "androidx.core:core"))
        assertEquals(listOf(corp, central), plan(script, "com.corp:lib"))
        assertEquals(listOf(corp), plan("mavenCentral { content { excludeGroup(\"com.corp\") } }; maven(\"$corp\")", "com.corp:lib"))
    }

    fun `test exclusive content goes to its repository alone`() {
        for (rule in listOf(
            "includeGroup(\"com.corp\")", "includeGroupByRegex(\"com\\\\.corp.*\")", "includeGroupAndSubgroups(\"com\")",
            "includeModule(\"com.corp\", \"lib\")", "includeGroup 'com.corp'",
            // These could name any group.
            "includeGroup(corpGroup)", "listOf(\"com.corp\").forEach { includeGroup(it) }", "for (g in groups) { includeGroup(g) }",
            "groups.forEach(::includeGroup)", "corpGroups()", "includeGroup(\"com.\" + name)",
        )) {
            val exclusive = "exclusiveContent { forRepository { maven(\"$corp\") }; filter { $rule } }"
            assertEquals(rule, listOf(corp), plan("mavenCentral(); $exclusive", "com.corp:lib"))
        }
        val hidden = "mavenCentral(); exclusiveContent { forRepositories(elsewhere); filter { includeGroup(\"com.corp\") } }"
        assertEquals(listOf(null), plan(hidden, "com.corp:lib"))
        assertEquals(listOf(central), plan(hidden, "com.squareup.okio:okio"))
    }

    fun `test exclusive content behind a condition may claim anything`() {
        for (script in listOf("if (corp) { %s }", "corp?.let { %s }", "listOf(1).forEach { if (it) { %s } }")) {
            val hidden = script.format("exclusiveContent { forRepository { maven(\"$corp\") }; filter { includeGroup(\"com.corp\") } }")
            assertEquals(script, listOf(null), plan("mavenCentral(); $hidden", "com.corp:lib"))
        }
    }

    fun `test an unreadable filter ends the search`() {
        for (rule in listOf("groups.forEach { includeGroup(it) }", "excludeGroup(name)", "excludeVersion(\"com.corp\", \"lib\", \"1\")", "onlyForConfigurations(\"x\")")) {
            val filter = "content { $rule }"
            assertEquals(rule, listOf(corp), plan("maven(\"$corp\") { $filter }; mavenCentral()", "com.corp:lib"))
            assertEquals("a public one with $rule isn't asked", emptyList<String?>(), plan("google { $filter }; mavenCentral()", "com.corp:lib"))
        }
    }

    fun `test a repository for snapshots is skipped`() {
        assertEquals(listOf(central), addresses("maven(\"$corp\") { mavenContent { snapshotsOnly() } }; mavenCentral()"))
    }

    fun `test mavenLocal is a folder, unless Maven's settings move it`() {
        val local = settings("mavenLocal()").dependencies.single()
        assertEquals(LocalMaven.home!!.resolve("repository"), local.folder)
        assertFalse(local.holds(Coordinate("com.corp", "lib")))
        Files.createDirectories(local.folder!!.resolve("com/corp/lib/1.0"))
        assertTrue(local.holds(Coordinate("com.corp", "lib")))

        Files.writeString(LocalMaven.home!!.resolve("settings.xml"), "<settings><localRepository>/elsewhere</localRepository></settings>")
        assertNull(settings("mavenLocal()").dependencies.single().folder)
    }

    fun `test reads a root build script, or admits that it can't`() {
        val script = """
            buildscript { repositories { gradlePluginPortal() } }
            allprojects { repositories { google(); maven { url 'https://maven.corp.example/releases' } } }
            """
        assertEquals(listOf(google, corp), RepositoryScripts.rootBuild(script)?.map { it.url })
        assertNull(RepositoryScripts.rootBuild("publishing { repositories { maven(\"$corp\") } }\nrepositories { google() }"))
    }

    fun `test broken scripts don't hang or throw`() {
        for (script in listOf("repositories {", "repositories { maven { url = \"", "}}}((", "\"\"\"", "/*", "repositories { maven(", "a.", ".", "(((", "plugins { id(")) {
            RepositoryScripts.settings(script)
            RepositoryScripts.settings("dependencyResolutionManagement { $script")
            RepositoryScripts.rootBuild(script)
        }
    }
}
