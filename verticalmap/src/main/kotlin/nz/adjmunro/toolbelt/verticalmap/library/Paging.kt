package nz.adjmunro.toolbelt.verticalmap.library

/** `Pager { BookPages(api) }`. The pager calls `load` for the next page. */
internal object Paging : LibraryRule {
    override fun handled(superType: String): String? = when (superType) {
        "androidx.paging.PagingSource", "androidx.paging.RemoteMediator" -> "load"
        "androidx.paging.rxjava2.RxPagingSource", "androidx.paging.rxjava3.RxPagingSource", "androidx.paging.rxjava2.RxRemoteMediator", "androidx.paging.rxjava3.RxRemoteMediator" -> "loadSingle"
        "androidx.paging.ListenableFuturePagingSource", "androidx.paging.ListenableFutureRemoteMediator" -> "loadFuture"
        else -> null
    }
}
