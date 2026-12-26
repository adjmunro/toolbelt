package javax.inject

@Target(AnnotationTarget.CONSTRUCTOR, AnnotationTarget.FIELD)
annotation class Inject
annotation class Named(val value: String)
annotation class Qualifier
