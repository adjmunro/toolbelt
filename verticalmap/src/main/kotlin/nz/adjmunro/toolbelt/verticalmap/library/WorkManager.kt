package nz.adjmunro.toolbelt.verticalmap.library

/** Nothing calls `doWork`. Whoever enqueues a worker only names its class. */
internal object WorkManager : LibraryRule {
    override fun started(superType: String): String? = when (superType) {
        "androidx.work.CoroutineWorker", "androidx.work.Worker", "androidx.work.RxWorker" -> "doWork"
        "androidx.work.ListenableWorker" -> "startWork"
        else -> null
    }
}
