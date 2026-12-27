package nz.adjmunro.toolbelt.verticalmap.library

import nz.adjmunro.toolbelt.verticalmap.LibraryCall
import nz.adjmunro.toolbelt.verticalmap.Opening
import nz.adjmunro.toolbelt.verticalmap.hasAnnotation
import nz.adjmunro.toolbelt.verticalmap.isComposable
import org.jetbrains.kotlin.psi.KtNamedFunction

/** Compose Navigation, old and new, and what puts a composable into an Activity, a Fragment or a window. */
internal object ComposeScreens : LibraryRule {
    override fun opening(call: LibraryCall): Opening? {
        val name = call.name.substringAfterLast('.')
        return when {
            name in ENTRIES && call.packageName.startsWith("androidx.navigation") -> Opening.NAVIGATION
            name == "bottomSheet" && call.packageName in SHEETS -> Opening.NAVIGATION
            name in CONTENT && call.packageName.startsWith("androidx.") -> Opening.CONTENT
            else -> null
        }
    }

    /** Not `NavHost`, whose block isn't a screen but has them in it. */
    private val ENTRIES = setOf("composable", "dialog", "entry", "NavEntry")

    /** Where a sheet that navigation opens is from, now and before it moved to AndroidX. */
    private val SHEETS = setOf("androidx.compose.material.navigation", "com.google.accompanist.navigation.material")
    private val CONTENT = setOf("setContent", "ComposeUIViewController", "ComposeViewport", "Window", "singleWindowApplication")
}

/** A library that writes the navigation itself for every composable with its annotation. */
internal object GeneratedNavigation : LibraryRule {
    override fun destination(function: KtNamedFunction): String? =
        function.name?.takeIf { function.isComposable() && function.hasAnnotation("Destination") }?.let { "${it}Destination" }
}
