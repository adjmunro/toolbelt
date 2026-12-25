package nz.adjmunro.toolbelt.exceptions

import nz.adjmunro.toolbelt.core.Feature
import nz.adjmunro.toolbelt.core.FeatureToggleListener

object ExceptionsFeature : Feature("exceptions")

/** Adds or clears the warnings in open editors as soon as the toggle changes. */
class ExceptionsToggleListener : FeatureToggleListener {
    override fun featureToggled(featureId: String, enabled: Boolean) {
        if (featureId == ExceptionsFeature.id) recheckOpenFiles()
    }
}
