package org.koin.core.scope

import org.koin.core.qualifier.Qualifier

class Scope {
    inline fun <reified T> get(qualifier: Qualifier? = null): T = TODO()
}
