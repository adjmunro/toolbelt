package org.koin.core.module

import org.koin.core.qualifier.Qualifier
import org.koin.core.scope.Scope

class KoinDefinition<T>
class Module {
    inline fun <reified T> single(qualifier: Qualifier? = null, noinline definition: Scope.() -> T): KoinDefinition<T> = KoinDefinition()
    inline fun <reified T> factory(qualifier: Qualifier? = null, noinline definition: Scope.() -> T): KoinDefinition<T> = KoinDefinition()
}
