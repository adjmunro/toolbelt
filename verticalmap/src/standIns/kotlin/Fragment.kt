package androidx.fragment.app

import androidx.lifecycle.ViewModel

open class Fragment {
    open fun onViewCreated(view: android.view.View) {}
}

inline fun <reified VM : ViewModel> Fragment.viewModels(): Lazy<VM> = TODO()
