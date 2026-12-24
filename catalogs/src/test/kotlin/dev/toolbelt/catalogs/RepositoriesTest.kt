package dev.toolbelt.catalogs

import junit.framework.TestCase

class RepositoriesTest : TestCase() {
    private val central = PublicRepositories.CENTRAL_URL
    private val google = PublicRepositories.GOOGLE_URL
    private val portal = PublicRepositories.PLUGIN_PORTAL_URL
    private val corp = "https://maven.corp.example/releases/"

    private fun plan(script: String, coordinate: String, isPlugin: Boolean = false): Pair<List<String?>, List<String>> {
        val (group, name) = coordinate.split(":")
        val repositories = RepositoryScripts.parse(script).let { if (isPlugin) it.plugins else it.dependencies }
        val plan = LookupPlan.of(Coordinate(group, name), isPlugin, repositories)
        return plan.declared.map { it.url } to plan.extra
    }

    fun `test reads Kotlin and Groovy settings`() {
        val kotlin = """
            pluginManagement { repositories { gradlePluginPortal(); maven("https://plugins.corp.example") } }
            // repositories { maven("https://comment.example") }
            dependencyResolutionManagement {
                repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
                repositories {
                    google()
                    mavenCentral()
                    maven { url = uri("$corp") }
                    maven(url = "https://named.example/m2/") { name = "Named" }
                    mavenLocal()
                }
            }
            """
        val groovy = """
            pluginManagement { repositories { gradlePluginPortal(); maven { url 'https://plugins.corp.example' } } }
            /* repositories { maven { url 'https://comment.example' } } */
            dependencyResolutionManagement {
                repositories {
                    google()
                    mavenCentral()
                    maven { url "$corp" }
                    maven {
                        name = 'Named'
                        url = uri('https://named.example/m2')
                    }
                }
            }
            """
        for (script in listOf(kotlin, groovy)) {
            val found = RepositoryScripts.parse(script)
            assertEquals(listOf(google, central, corp, "https://named.example/m2/"), found.dependencies.map { it.url })
            assertEquals(listOf(portal, "https://plugins.corp.example/"), found.plugins.map { it.url })
        }
    }

    fun `test ignores where the build publishes to`() {
        val found = RepositoryScripts.parse("publishing { repositories { maven(\"$corp\") } }\nrepositories { mavenCentral() }")
        assertEquals(listOf(central), found.dependencies.map { it.url })
    }

    fun `test drops credentials from an address`() {
        val found = RepositoryScripts.parse("repositories { maven(\"https://me:secret@maven.corp.example/releases\") }")
        assertEquals(listOf(corp), found.dependencies.map { it.url })
    }

    fun `test an address built at run time is kept as unknown`() {
        val dollar = "$"
        for (script in listOf("maven(\"https://${dollar}host/m2\")", "maven { url = uri(corpUrl) }", "maven { url = uri(\"${dollar}{base}/m2\") }")) {
            val repository = RepositoryScripts.parse("repositories { $script }").dependencies.single()
            assertNull(script, repository.url)
            assertFalse(script, repository.isPublic)
        }
    }

    fun `test a group claimed only by a private repository stays private`() {
        for (rule in listOf(
            "includeGroup(\"com.corp\")", "includeGroupByRegex(\"com\\\\.corp.*\")", "includeGroupAndSubgroups(\"com\")",
            "includeModule(\"com.corp\", \"lib\")", "includeGroup 'com.corp'", "includeGroup(corpGroup)",
        )) {
            val script = "repositories { mavenCentral(); google(); maven { url = uri(\"$corp\"); content { $rule } } }"
            assertEquals(rule, listOf(corp) to emptyList<String>(), plan(script, "com.corp:lib"))
        }
    }

    fun `test a filter on a private repository keeps other groups away from it`() {
        val script = "repositories { mavenCentral(); maven(\"$corp\") { content { includeGroup(\"com.corp\") } } }"
        assertEquals(listOf(central), plan(script, "com.squareup.okio:okio").first)
    }

    fun `test exclusive content goes to its repository alone`() {
        val script = """
            repositories {
                mavenCentral()
                exclusiveContent {
                    forRepository { maven("$corp") }
                    filter { includeGroup("com.corp") }
                }
                exclusiveContent {
                    forRepositories(elsewhere)
                    filter { includeGroup("com.hidden") }
                }
            }
            """
        assertEquals(listOf(corp) to emptyList<String>(), plan(script, "com.corp:lib"))
        assertEquals(listOf(null) to emptyList<String>(), plan(script, "com.hidden:lib"))
        assertEquals(listOf(central), plan(script, "com.squareup.okio:okio").first)
    }

    fun `test a group shut out of a public repository isn't asked for in any other`() {
        val script = "repositories { maven(\"$corp\"); mavenCentral { content { excludeGroup(\"com.corp\") } } }"
        assertEquals(listOf(corp) to emptyList<String>(), plan(script, "com.corp:lib"))
    }

    fun `test private repositories come first and the likeliest public one next`() {
        val script = "repositories { mavenCentral(); google(); maven(\"$corp\") }"
        assertEquals(listOf(corp, google, central), plan(script, "androidx.core:core").first)
        assertEquals(listOf(corp, central, google), plan(script, "com.squareup.okio:okio").first)
    }

    fun `test public repositories the project leaves out come last`() {
        assertEquals(emptyList<String?>() to listOf(portal, central, google), plan("", "a.b:a.b.gradle.plugin", isPlugin = true))
        assertEquals(listOf(central) to listOf(google, portal), plan("repositories { mavenCentral() }", "a:b"))
    }

    fun `test broken scripts don't hang or throw`() {
        for (script in listOf("repositories {", "repositories { maven { url = \"", "}}}((", "\"\"\"", "/*", "repositories { maven(")) {
            RepositoryScripts.parse(script)
        }
    }
}
