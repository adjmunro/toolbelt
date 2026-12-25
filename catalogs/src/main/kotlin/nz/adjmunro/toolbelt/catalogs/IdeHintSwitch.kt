package nz.adjmunro.toolbelt.catalogs

import com.intellij.codeInsight.hints.declarative.DeclarativeInlayHintsSettings
import com.intellij.codeInsight.hints.declarative.InlayHintsProviderExtensionBean
import com.intellij.codeInsight.hints.declarative.InlayHintsProviderFactory
import com.intellij.codeInsight.hints.declarative.InlayProviderInfo
import com.intellij.ide.AppLifecycleListener
import com.intellij.lang.Language
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.util.xmlb.annotations.OptionTag
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps the IDE's own hint for `libs.foo` in Kotlin scripts from showing next to ours. The IDE's covers
 * libraries and plugins only, cuts them off after 30 characters, needs a sync first and can't be clicked.
 *
 * This is a provider factory because the IDE asks the factories right before each pass, so the switch is always
 * up to date. It provides no hints itself.
 */
internal class IdeHintSwitch : InlayHintsProviderFactory {
    override fun getProvidersForLanguage(language: Language): List<InlayProviderInfo> {
        service<IdeHint>().update()
        return emptyList()
    }

    override fun getSupportedLanguages(): Set<Language> = emptySet()

    override fun getProviderInfo(language: Language, providerId: String): InlayProviderInfo? = null
}

/**
 * Turns off the default of the IDE's hint, in memory only, so whoever ticks it in Settings, Editor, Inlay Hints
 * still gets it.
 *
 * Apply on that page stores the state of every hint, though, and then our default ends up in the user's settings as
 * if they had chosen it. So this remembers whether they had a choice of their own, and if not, removes what got stored.
 */
@Service
@State(name = "ToolbeltCatalogsIdeHint", storages = [Storage("toolbelt.xml")])
internal class IdeHint : SerializablePersistentStateComponent<IdeHint.Data>(Data()), Disposable {
    data class Data(
        /** The user had nothing stored when we changed the default, so a stored "off" comes from us. */
        @JvmField @field:OptionTag val isOffBecauseOfUs: Boolean = false,
    )

    private val isTidying = AtomicBoolean()
    @Volatile private var isClosing = false

    fun update() {
        isClosing = false
        val isOursOn = isOursOn()
        setDefault(!isOursOn)
        val isSettled = state.isOffBecauseOfUs == isOffBecauseOfUs(isOursOn) && !(state.isOffBecauseOfUs && stored() == false)
        if (isSettled || !isTidying.compareAndSet(false, true)) return
        // Not while the settings dialog is open: its page would store the old state again on OK.
        ApplicationManager.getApplication().invokeLater({
            isTidying.set(false)
            tidy(isOursOn())
        }, ModalityState.nonModal())
    }

    private fun tidy(isOursOn: Boolean) {
        if (stored() == false && state.isOffBecauseOfUs) forgetStored()
        val isOffBecauseOfUs = isOffBecauseOfUs(isOursOn)
        updateState { it.copy(isOffBecauseOfUs = isOffBecauseOfUs) }
    }

    /** A stored "on" is the user's own choice, and so is any "off" that follows it. */
    private fun isOffBecauseOfUs(isOursOn: Boolean): Boolean =
        isOursOn && when (stored()) {
            null -> true
            true -> false
            false -> state.isOffBecauseOfUs
        }

    /** The IDE saves its settings right after this. */
    fun closing() {
        tidy(isOursOn())
        isClosing = true
    }

    /** The plugin unloads. When the IDE closes there is nothing left to do, and its services may be gone. */
    override fun dispose() {
        if (isClosing) return
        setDefault(true)
        tidy(isOursOn = false)
    }

    private fun isOursOn(): Boolean =
        CatalogsSettings.isOn { it.scriptHints } && runReadActionBlocking { DeclarativeInlayHintsSettings.getInstance().isProviderEnabled(OUR_PROVIDER) } != false

    private fun stored(): Boolean? = runReadActionBlocking { DeclarativeInlayHintsSettings.getInstance().isProviderEnabled(IDE_PROVIDER) }

    private fun forgetStored() = runWriteAction {
        val hints = DeclarativeInlayHintsSettings.getInstance()
        // Only this marks the settings as changed. Removing alone might not get saved.
        hints.setProviderEnabled(IDE_PROVIDER, true)
        hints.state.providerIdToEnabled.remove(IDE_PROVIDER)
    }

    private fun setDefault(isEnabled: Boolean) {
        val hint = InlayHintsProviderExtensionBean.EP.extensionList.firstOrNull { it.providerId == IDE_PROVIDER } ?: return
        if (hint.isEnabledByDefault != isEnabled) hint.isEnabledByDefault = isEnabled
    }

    companion object {
        const val IDE_PROVIDER = "gradle.version.catalog.version"
        const val OUR_PROVIDER = "nz.adjmunro.toolbelt.catalogs.kotlin"
    }
}

/** Leaves the IDE's settings clean in case the plugin gets removed before the next start. */
internal class IdeHintCloser : AppLifecycleListener {
    override fun appClosing() = service<IdeHint>().closing()
}
