package androidx.paging

import kotlinx.coroutines.flow.Flow

abstract class PagingSource<K : Any, V : Any> {
    abstract suspend fun load(key: K?): List<V>
}
abstract class RemoteMediator<K : Any, V : Any> {
    abstract suspend fun load(key: K?): Boolean
}
class PagingData<T : Any>
class Pager<K : Any, V : Any>(mediator: RemoteMediator<K, V>? = null, source: () -> PagingSource<K, V>) {
    val flow: Flow<PagingData<V>> = TODO()
}
