package org.koin.core.module.dsl

import org.koin.core.module.KoinDefinition
import org.koin.core.module.Module

inline fun <reified R, A> Module.singleOf(crossinline constructor: (A) -> R, noinline options: KoinDefinition<R>.() -> Unit = {}): KoinDefinition<R> = KoinDefinition()
inline fun <reified R> Module.singleOf(crossinline constructor: () -> R, noinline options: KoinDefinition<R>.() -> Unit = {}): KoinDefinition<R> = KoinDefinition()
inline fun <reified R, A> Module.viewModelOf(crossinline constructor: (A) -> R): KoinDefinition<R> = KoinDefinition()
inline fun <reified T> KoinDefinition<out T>.bind() {}
