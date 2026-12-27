package androidx.navigation.compose

import androidx.compose.runtime.Composable

class NavController {
    fun navigate(route: Any) {}
}
class NavGraphBuilder
class NavBackStackEntry

@Composable
fun NavHost(controller: NavController, start: Any, builder: NavGraphBuilder.() -> Unit) {}

inline fun <reified T : Any> NavGraphBuilder.composable(noinline content: @Composable (NavBackStackEntry) -> Unit) {}
fun NavGraphBuilder.composable(route: String, content: @Composable (NavBackStackEntry) -> Unit) {}
