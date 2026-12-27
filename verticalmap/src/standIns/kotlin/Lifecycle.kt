package androidx.lifecycle

import kotlinx.coroutines.CoroutineScope

abstract class ViewModel {
    protected open fun onCleared() {}
}

val ViewModel.viewModelScope: CoroutineScope get() = TODO()

abstract class LiveData<T> {
    open val value: T? get() = TODO()
    fun observe(owner: Any, observer: (T) -> Unit) {}
}

open class MutableLiveData<T>(initial: T? = null) : LiveData<T>() {
    override var value: T? = initial
    open fun postValue(value: T) {}
}
