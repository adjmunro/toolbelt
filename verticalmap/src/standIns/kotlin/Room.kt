package androidx.room

import kotlin.reflect.KClass

annotation class Dao
annotation class Database(val entities: Array<KClass<*>>)
annotation class Entity(val tableName: String = "")
annotation class Embedded
annotation class Query(val value: String)
annotation class Insert
annotation class Upsert
annotation class Delete

abstract class RoomDatabase
suspend fun <R> RoomDatabase.withTransaction(block: suspend () -> R): R = block()
