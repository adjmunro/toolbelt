package android.app

open class Activity : android.content.Context() {
    protected open fun onCreate(state: android.os.Bundle?) {}
}
open class Application : android.content.Context() {
    open fun onCreate() {}
}
abstract class Service : android.content.Context()
