package androidx.activity


open class ComponentActivity : android.app.Activity()

inline fun <reified VM : androidx.lifecycle.ViewModel> ComponentActivity.viewModels(): Lazy<VM> = TODO()
