package org.koin.core.module

import org.koin.core.scope.Scope

class KoinDefinition<T>
class Module {
    inline fun <reified T> single(noinline definition: Scope.() -> T): KoinDefinition<T> = KoinDefinition()
    inline fun <reified T> factory(noinline definition: Scope.() -> T): KoinDefinition<T> = KoinDefinition()
}
