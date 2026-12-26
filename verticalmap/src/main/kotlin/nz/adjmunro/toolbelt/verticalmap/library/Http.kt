package nz.adjmunro.toolbelt.verticalmap.library

import nz.adjmunro.toolbelt.verticalmap.LibraryCall
import nz.adjmunro.toolbelt.verticalmap.Reach
import nz.adjmunro.toolbelt.verticalmap.hasAnnotation
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedFunction

/** An interface with `@GET` functions, for Retrofit or for anything else that has the same annotations. */
internal object AnnotatedHttp : LibraryRule {
    override fun reach(declaration: KtClassOrObject): Reach? = Reach.NETWORK.takeIf {
        declaration.declarations.any { it is KtNamedFunction && it.hasAnnotation(*METHODS) }
    }

    private val METHODS = arrayOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS", "HTTP")
}

/**
 * A class that puts its own Retrofit together. One that only looks at a `Response` is not the network, as the interface
 * it got that from is.
 */
internal object Retrofit : LibraryRule {
    override val packages = listOf("retrofit2")

    override fun reach(call: LibraryCall): Reach? = Reach.NETWORK.takeIf { call.owner == "retrofit2.Retrofit" || call.owner == "retrofit2.Retrofit.Builder" }
}

/** Whoever sends something through the client. Not whoever only reads the response. */
internal object Ktor : LibraryRule {
    override val packages = listOf("io.ktor.client")

    override fun reach(call: LibraryCall): Reach? =
        Reach.NETWORK.takeIf { call.receiver == CLIENT || call.owner == CLIENT && !call.name.endsWith(".close") && !call.name.endsWith(".HttpClient") }

    private const val CLIENT = "io.ktor.client.HttpClient"
}
