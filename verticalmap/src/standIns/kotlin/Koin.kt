package org.koin.dsl

import org.koin.core.module.Module

fun module(definitions: Module.() -> Unit): Module = Module()
infix fun <S : Any> org.koin.core.module.KoinDefinition<out S>.bind(type: kotlin.reflect.KClass<S>): org.koin.core.module.KoinDefinition<out S> = this
