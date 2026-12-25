package nz.adjmunro.toolbelt.core

import com.intellij.util.messages.Topic

/** Told about every feature's toggle, so check the ID. Only called when the value really changed. */
fun interface FeatureToggleListener {
    fun featureToggled(featureId: String, enabled: Boolean)

    companion object {
        @JvmField
        @Topic.AppLevel
        val TOPIC: Topic<FeatureToggleListener> = Topic(FeatureToggleListener::class.java, Topic.BroadcastDirection.NONE)
    }
}
