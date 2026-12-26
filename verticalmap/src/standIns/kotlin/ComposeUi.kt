package androidx.compose.material3

import androidx.compose.runtime.Composable

@Composable
fun Text(text: String) {}

@Composable
fun Button(onClick: () -> Unit, content: @Composable () -> Unit) {}

@Composable
fun Column(content: @Composable () -> Unit) {}
