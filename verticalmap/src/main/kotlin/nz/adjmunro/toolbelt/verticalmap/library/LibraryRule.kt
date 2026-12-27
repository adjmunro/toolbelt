package nz.adjmunro.toolbelt.verticalmap.library

import nz.adjmunro.toolbelt.verticalmap.Definition
import nz.adjmunro.toolbelt.verticalmap.LibraryCall
import nz.adjmunro.toolbelt.verticalmap.Opening
import nz.adjmunro.toolbelt.verticalmap.Reach
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction

/**
 * What one library means for a map. A rule only says what it knows, and a library without one is a possible end.
 * All of it is called in a read action.
 */
internal interface LibraryRule {
    /** Whether a class is network or storage because of how it is annotated. */
    fun reach(declaration: KtClassOrObject): Reach? = null

    /**
     * Packages, one of which a file names if a call in it can be a [reach]. A rule that knows such calls has to have them, as
     * nobody looks at the calls in any other file.
     */
    val packages: List<String> get() = emptyList()

    /** Whether the class that makes this call is network or storage. */
    fun reach(call: LibraryCall): Reach? = null

    /** The functions of [store] that put into a table what [read] takes out of it. */
    context(_: KaSession)
    fun fillers(read: KtNamedFunction, store: KtClassOrObject): List<KtNamedFunction> = emptyList()

    /** Words, one of which is in every file with a definition. */
    val definitionWords: Set<String> get() = emptySet()

    /** Whatever in [file] may say how a type is provided. It has to name that type, and [definition] then takes a closer look. */
    fun definitionsIn(file: KtFile): List<KtElement> = emptyList()

    /** What [element] says, if it is one of [definitionsIn] and does say something. */
    context(_: KaSession)
    fun definition(element: KtElement): Definition? = null

    /** Whether [element], one of [definitionsIn], is a definition at all, even if [definition] can't tell what it provides. */
    context(_: KaSession)
    fun isDefinition(element: KtElement): Boolean = true

    /** The function of [superType], if that is a class whose subclasses the library starts by themselves. */
    fun started(superType: String): String? = null

    /**
     * The function of [superType] that the library calls on each object of it that it gets. As nobody else does, whoever makes
     * the object counts as calling it.
     */
    fun handled(superType: String): String? = null

    /** Whether the library shows whatever is in the block of this call as a screen. */
    fun opening(call: LibraryCall): Opening? = null

    /** What generated code calls the destination of a screen. Null for a function that isn't one. */
    fun destination(function: KtNamedFunction): String? = null
}

/** Every library with a rule. */
internal val LIBRARIES: List<LibraryRule> = listOf(
    Dagger, Koin, AnnotatedHttp, Retrofit, Ktor, Room, DataStore, SharedPreferences, WorkManager, Paging, ComposeScreens, GeneratedNavigation,
)

/**
 * Whether a call to a library without a rule says nothing about where a path ends. These are the Kotlin, Android and
 * Compose libraries, and those for logging, analytics, images, and reading and writing JSON and the like.
 */
internal fun isPlumbing(call: LibraryCall): Boolean =
    !call.isFunction || call.isComposable || call.isIn(PLUMBING) || call.isReporter() || call.isLogger() || call.receiver?.startsWith("androidx.compose.") == true

private fun LibraryCall.isIn(packages: List<String>): Boolean = packages.any { packageName == it || packageName.startsWith("$it.") }

/** For crashes, statistics or images. There are many for the first two, and most say what they are. */
internal fun LibraryCall.isReporter(): Boolean = isIn(REPORTERS) || name.lowercase().let { "analytics" in it || "crash" in it }

/** Not `com.blogging`, but `HttpLogging` and `org.logging`. */
internal fun LibraryCall.isLogger(): Boolean = isIn(LOGGERS) || Regex("""(?:Logg|(?<![A-Za-z])logg)(?:er|ing)""") in name

private val REPORTERS = listOf(
    "io.sentry", "org.acra", "com.bugsnag", "com.datadog",
    "com.google.firebase.analytics", "com.google.firebase.crashlytics", "com.google.firebase.perf", "com.mixpanel", "com.amplitude", "com.segment",
    "coil", "coil3", "com.bumptech.glide", "com.squareup.picasso", "com.facebook.fresco", "com.airbnb.lottie",
)

private val LOGGERS = listOf("timber", "co.touchlab.kermit", "io.github.aakira.napier", "org.slf4j")

/** One of these is in every file with such a call. */
internal val REPORTER_WORDS = REPORTERS.map { "$it." } + listOf("nalytics", "crash", "Crash")
internal val LOGGER_WORDS = LOGGERS.map { "$it." } + listOf("ogger", "ogging")

private val PLUMBING = REPORTERS + LOGGERS + listOf(
    // Kotlin, Java, Android and Compose
    "kotlin", "kotlinx", "java", "javax", "jakarta", "android", "androidx", "org.jetbrains", "com.google.android.material", "com.google.accompanist",
    // Dependency injection and navigation
    "dagger", "org.koin", "dev.zacsweers.metro", "me.tatarko.inject", "com.ramcosta.composedestinations", "cafe.adriaan.voyager",
    // JSON and the like
    "com.google.gson", "com.squareup.moshi", "com.fasterxml.jackson", "com.google.protobuf", "com.squareup.wire", "com.google.flatbuffers", "org.json",
)
