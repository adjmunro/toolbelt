package androidx.compose.foundation.lazy

import androidx.compose.runtime.Composable

interface LazyListScope {
    fun item(content: @Composable () -> Unit)
}

@Composable
fun LazyColumn(content: LazyListScope.() -> Unit) {}
