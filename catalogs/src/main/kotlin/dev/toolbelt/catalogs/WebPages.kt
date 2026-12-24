package dev.toolbelt.catalogs

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.patterns.PlatformPatterns
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.psi.ElementManipulators
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.PsiReferenceContributor
import com.intellij.psi.PsiReferenceProvider
import com.intellij.psi.PsiReferenceRegistrar
import com.intellij.psi.SyntheticElement
import com.intellij.psi.impl.FakePsiElement
import com.intellij.util.ProcessingContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jdom.Element
import org.toml.lang.psi.TomlLiteral

/** Addresses of pages about an artefact. */
internal object WebPages {
    /** The page for a library on the site the user picked. Google's artefacts aren't on Maven Central. */
    fun library(coordinate: Coordinate, target: BrowserTarget): String = when {
        target == BrowserTarget.MVN_REPOSITORY -> "https://mvnrepository.com/artifact/${coordinate.group}/${coordinate.name}"
        PublicRepositories.looksGoogleHosted(coordinate) ->
            "https://maven.google.com/web/index.html#${coordinate.group}:${coordinate.name}"
        else -> "https://central.sonatype.com/artifact/${coordinate.group}/${coordinate.name}"
    }

    fun artefact(dependency: Dependency): String = when (dependency) {
        is LibraryEntry -> library(dependency.coordinate, CatalogsSettings.getInstance().state.browserTarget)
        is PluginEntry -> "https://plugins.gradle.org/plugin/${dependency.id}"
    }

    /** Release notes that need no lookup, or null. */
    fun knownReleaseNotes(coordinate: Coordinate, version: String): String? {
        val group = coordinate.group
        return when {
            coordinate == Coordinate("androidx.compose", "compose-bom") ->
                "https://developer.android.com/develop/ui/compose/bom/bom-mapping"
            group == "androidx" || group.startsWith("androidx.") -> androidx(group, version)
            group == "com.android.tools.build" || group.startsWith("com.android.") && coordinate.name.endsWith(".gradle.plugin") ->
                "https://developer.android.com/build/releases/gradle-plugin"
            group == "com.google.android.gms" -> "https://developers.google.com/android/guides/releases"
            group == "com.google.firebase" && PublicRepositories.looksGoogleHosted(coordinate) ->
                "https://firebase.google.com/support/release-notes/android"
            else -> null
        }
    }

    private fun androidx(group: String, version: String): String {
        val segments = group.removePrefix("androidx").removePrefix(".").split(".")
        // androidx.test.espresso is on the page for androidx.test.
        val page = segments.indices.reversed().map { segments.take(it + 1).joinToString("-") }.firstOrNull { it in ANDROIDX_PAGES }
        val base = "https://developer.android.com/jetpack/androidx"
        return if (page == null) "$base/versions" else "$base/releases/$page#$version"
    }

    /** GitHub's releases page if the POM points at GitHub, else the project's own page. */
    fun fromPom(pom: Element): String? {
        val scm = child(pom, "scm")
        val addresses = listOfNotNull(
            text(scm, "url"), text(scm, "connection"), text(scm, "developerConnection"), text(pom, "url"),
            text(child(pom, "issueManagement"), "url"),
        )
        addresses.firstNotNullOfOrNull { GITHUB.find(it) }?.let { match ->
            val (owner, name) = match.destructured
            return "https://github.com/$owner/${name.removeSuffix(".git")}/releases"
        }
        return text(pom, "url")?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
    }

    fun child(element: Element?, name: String): Element? = element?.children?.firstOrNull { it.name == name }

    fun text(element: Element?, name: String): String? = child(element, name)?.textTrim?.ifEmpty { null }

    private val GITHUB = Regex("""github\.com[/:]([A-Za-z0-9-]+)/([A-Za-z0-9._-]+)""")

    /**
     * From https://developer.android.com/jetpack/androidx/versions on 2026-12-25. The site answers 200 for pages
     * that don't exist, so a guess can't be checked.
     */
    private val ANDROIDX_PAGES = """
        a2ui a2ui-compose activity ads annotation annotation-keep appcompat appfunctions appsearch arch-core archive
        asynclayoutinflater autofill benchmark biometric bluetooth browser camera camera-featurecombinationquery
        camera-media3 camera-viewfinder car car-app cardview collection compose compose-animation compose-compiler
        compose-foundation compose-kotlin compose-material compose-material3 compose-material3-adaptive compose-remote
        compose-remote-foundation compose-runtime compose-ui concurrent constraintlayout contentpager coordinatorlayout
        core core-locationbutton core-uwb credentials credentials-agesignals credentials-providerevents
        credentials-registry cursoradapter customview databinding datastore documentfile draganddrop drawerlayout
        dynamicanimation emoji emoji2 enterprise exifinterface fragment games glance glance-adaptive glance-wear graphics
        gridlayout health health-connect heifwriter hilt ink input interpolator javascriptengine jetifier leanback legacy
        lifecycle lint loader localbroadcastmanager media media3 mediarouter metrics multidex navigation navigation3
        navigationevent paging palette pdf people percentlayout performance photopicker preference print
        privacysandbox-activity privacysandbox-ads privacysandbox-plugins privacysandbox-sdkruntime privacysandbox-tools
        privacysandbox-ui profileinstaller recommendation recyclerview remotecallback resourceinspection room room3
        savedstate security sharetarget slice slidingpanelayout sqlite startup swiperefreshlayout test test-backup test-ext
        test-uiautomator text-vertical textclassifier tracing transition tv tvprovider vectordrawable versionedparcelable
        viewpager viewpager2 wear wear-compose wear-compose-remote wear-protolayout wear-tiles wear-watchface
        wear-watchfacepush web webgpu webkit window window-extensions-core work xr-arcore xr-compose xr-compose-material3
        xr-glimmer xr-projected xr-runtime xr-scenecore
    """.trim().split(Regex("\\s+")).toSet()
}

/** What the gutter needs to find release notes once the read action is over. */
internal class ReleaseNotesTarget(val coordinate: Coordinate, val version: String, val repository: String, val fallback: String)

@Service(Service.Level.PROJECT)
internal class ReleaseNotes(private val project: Project, private val scope: CoroutineScope) {
    /** Opens the browser, after reading a POM or two if the address isn't known. */
    fun open(target: ReleaseNotesTarget) {
        scope.launch {
            val known = WebPages.knownReleaseNotes(target.coordinate, target.version)
            val url = known ?: withBackgroundProgress(project, "Finding release notes for ${target.coordinate}") { find(target) }
            BrowserUtil.browse(url)
        }
    }

    suspend fun find(target: ReleaseNotesTarget): String {
        WebPages.knownReleaseNotes(target.coordinate, target.version)?.let { return it }
        val online = VersionLookup.getInstance(project)::isOnline
        var coordinate = target.coordinate
        var version = target.version
        // A plugin's marker points at the real artefact, and that one may leave its address to a parent.
        repeat(MAX_POMS) {
            val pom = MavenClient.getInstance().pom(target.repository, coordinate, version, online) ?: return target.fallback
            WebPages.fromPom(pom)?.let { return it }
            val next = WebPages.child(pom, "parent")
                ?: WebPages.child(WebPages.child(pom, "dependencies"), "dependency")?.takeIf { coordinate.name.endsWith(".gradle.plugin") }
                ?: return target.fallback
            coordinate = Coordinate(
                WebPages.text(next, "groupId") ?: return target.fallback,
                WebPages.text(next, "artifactId") ?: return target.fallback,
            )
            version = WebPages.text(next, "version") ?: return target.fallback
            WebPages.knownReleaseNotes(coordinate, version)?.let { return it }
        }
        return target.fallback
    }

    companion object {
        private const val MAX_POMS = 4
        fun getInstance(project: Project): ReleaseNotes = project.service()
    }
}

/** Cmd-click on the string that names a library. Keys, `version.ref` and bundles stay with the IDE. */
internal class LibraryLinks : PsiReferenceContributor() {
    override fun registerReferenceProviders(registrar: PsiReferenceRegistrar) {
        registrar.registerReferenceProvider(PlatformPatterns.psiElement(TomlLiteral::class.java), Provider)
    }

    private object Provider : PsiReferenceProvider() {
        override fun acceptsTarget(target: PsiElement): Boolean = false

        override fun getReferencesByElement(element: PsiElement, context: ProcessingContext): Array<PsiReference> {
            val file = CatalogFiles.asCatalog(element.containingFile) ?: return PsiReference.EMPTY_ARRAY
            val library = Catalog.of(file).libraries.firstOrNull { element in it.nameLiterals } ?: return PsiReference.EMPTY_ARRAY
            val range = ElementManipulators.getValueTextRange(element)
            return arrayOf(LibraryReference(element as TomlLiteral, range, library.coordinate))
        }
    }
}

/** Not the platform's WebReference, because that underlines the text all the time. */
internal class LibraryReference(literal: TomlLiteral, range: TextRange, private val coordinate: Coordinate) :
    PsiReferenceBase<TomlLiteral>(literal, range, true) {
    /** Checks the setting here because the IDE keeps references until the file changes. */
    override fun resolve(): PsiElement? = if (CatalogsSettings.isOn { it.webLinks }) LibraryPage(element, coordinate) else null
}

internal class LibraryPage(private val literal: TomlLiteral, private val coordinate: Coordinate) : FakePsiElement(), SyntheticElement {
    override fun getParent(): PsiElement = literal
    override fun getName(): String = coordinate.toString()
    override fun getPresentableText(): String {
        val target = CatalogsSettings.getInstance().state.browserTarget
        return "Open $coordinate on " + when {
            target == BrowserTarget.MVN_REPOSITORY -> target.label
            PublicRepositories.looksGoogleHosted(coordinate) -> "Google Maven"
            else -> target.label
        }
    }

    override fun canNavigate(): Boolean = true
    override fun canNavigateToSource(): Boolean = false
    override fun navigate(requestFocus: Boolean) =
        BrowserUtil.browse(WebPages.library(coordinate, CatalogsSettings.getInstance().state.browserTarget))
}
