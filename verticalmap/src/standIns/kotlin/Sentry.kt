package io.sentry

object Sentry {
    fun captureException(error: Throwable) {}
    fun captureMessage(message: String) {}
}
