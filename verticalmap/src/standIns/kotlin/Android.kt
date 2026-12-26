package android.app

open class Activity : android.content.Context() {
    protected open fun onCreate(state: android.os.Bundle?) {}
}
abstract class Service : android.content.Context()
