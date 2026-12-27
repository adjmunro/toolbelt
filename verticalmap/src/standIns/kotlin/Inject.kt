package javax.inject

@Target(AnnotationTarget.CONSTRUCTOR, AnnotationTarget.FIELD)
annotation class Inject
@Qualifier
annotation class Named(val value: String)
annotation class Qualifier
interface Provider<T> { fun get(): T }
