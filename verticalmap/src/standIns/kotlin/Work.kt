package androidx.work

abstract class ListenableWorker {
    class Result
}
abstract class CoroutineWorker : ListenableWorker() {
    abstract suspend fun doWork(): Result
}
class WorkRequest
class WorkManager {
    fun enqueue(request: WorkRequest) {}
}
inline fun <reified W : ListenableWorker> OneTimeWorkRequestBuilder(): Builder = Builder()
class Builder {
    fun build(): WorkRequest = WorkRequest()
}
