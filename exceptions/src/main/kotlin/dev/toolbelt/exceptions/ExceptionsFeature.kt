package dev.toolbelt.exceptions

import dev.toolbelt.core.Feature
import dev.toolbelt.core.FeatureToggleListener

object ExceptionsFeature : Feature("exceptions")

/** Adds or clears the warnings in open editors as soon as the toggle changes. */
class ExceptionsToggleListener : FeatureToggleListener {
    override fun featureToggled(featureId: String, enabled: Boolean) {
        if (featureId == ExceptionsFeature.id) recheckOpenFiles()
    }
}
