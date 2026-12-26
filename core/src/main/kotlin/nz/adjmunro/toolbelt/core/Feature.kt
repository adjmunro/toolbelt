package nz.adjmunro.toolbelt.core

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * A module's handle on its own on/off toggle. Each module has one object:
 *
 * ```
 * object BlameFeature : Feature("blame")
 * ```
 *
 * and one entry in its `META-INF/toolbelt-blame.xml`, which puts the toggle on the Toolbelt page:
 *
 * ```
 * <extensions defaultExtensionNs="nz.adjmunro.toolbelt">
 *   <feature id="blame" displayName="Git blame" description="Shows who last changed the caret's line."/>
 * </extensions>
 * ```
 *
 * For the feature's own options, register a child page in the same file:
 *
 * ```
 * <extensions defaultExtensionNs="com.intellij">
 *   <applicationConfigurable parentId="nz.adjmunro.toolbelt.settings" id="nz.adjmunro.toolbelt.settings.blame"
 *       displayName="Git Blame" instance="nz.adjmunro.toolbelt.blame.BlameConfigurable"/>
 * </extensions>
 * ```
 */
abstract class Feature(val id: String) {
    /** Cheap, and safe on any thread. Check it on each call rather than caching it. */
    val isEnabled: Boolean
        get() = ToolbeltSettings.getInstance().isEnabled(id)

    /**
     * Calls [action] with the new value when the user flips this toggle, until [parent] is disposed.
     * Runs on the thread that made the change, which is the EDT for the settings page.
     *
     * To listen without a service of your own, implement [FeatureToggleListener] and declare it under
     * `<applicationListeners>` in the module's XML.
     */
    fun onToggle(parent: Disposable, action: (enabled: Boolean) -> Unit) {
        ApplicationManager.getApplication().messageBus.connect(parent)
            .subscribe(FeatureToggleListener.TOPIC, FeatureToggleListener { featureId, enabled ->
                if (featureId == id) action(enabled)
            })
    }

    /** Whether it is on, now and after each flip. For a coroutine that has nothing to do while it is off. */
    fun enabled(): Flow<Boolean> = callbackFlow {
        val listening = Disposer.newDisposable("Toolbelt toggle of $id")
        // Two flips at once can be heard in any order, so what counts is how it is now.
        onToggle(listening) { trySend(isEnabled) }
        trySend(isEnabled)
        awaitClose { Disposer.dispose(listening) }
    }.conflate().distinctUntilChanged()
}
