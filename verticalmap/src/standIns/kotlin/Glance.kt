package androidx.glance.appwidget

abstract class GlanceAppWidget {
    abstract suspend fun provideGlance(context: android.content.Context)
}
