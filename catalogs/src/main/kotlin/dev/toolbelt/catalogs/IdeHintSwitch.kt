package dev.toolbelt.catalogs

import com.intellij.codeInsight.hints.declarative.InlayHintsProviderExtensionBean
import com.intellij.codeInsight.hints.declarative.InlayHintsProviderFactory
import com.intellij.codeInsight.hints.declarative.InlayProviderInfo
import com.intellij.lang.Language
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service

/**
 * Keeps the IDE's own hint for `libs.foo` in Kotlin scripts from showing next to ours. The IDE's covers
 * libraries and plugins only, cuts them off after 30 characters, needs a sync first and can't be clicked.
 *
 * It changes the default of the IDE's hint in memory and leaves the user's settings alone. So whoever ticks the
 * IDE's hint in Settings, Editor, Inlay Hints still gets it, and nothing is left behind if this plugin goes.
 *
 * This is a provider factory because the IDE asks the factories right before each pass, so the default is always
 * up to date. It provides no hints itself.
 */
internal class IdeHintSwitch : InlayHintsProviderFactory {
    override fun getProvidersForLanguage(language: Language): List<InlayProviderInfo> {
        service<IdeHintDefault>().set(!CatalogsSettings.isOn { it.scriptHints })
        return emptyList()
    }

    override fun getSupportedLanguages(): Set<Language> = emptySet()

    override fun getProviderInfo(language: Language, providerId: String): InlayProviderInfo? = null
}

/** Puts the default back when the plugin unloads. */
@Service
internal class IdeHintDefault : Disposable {
    fun set(enabled: Boolean) {
        val hint = InlayHintsProviderExtensionBean.EP.extensionList.firstOrNull { it.providerId == IDE_PROVIDER } ?: return
        if (hint.isEnabledByDefault != enabled) hint.isEnabledByDefault = enabled
    }

    override fun dispose() = set(true)

    companion object {
        const val IDE_PROVIDER = "gradle.version.catalog.version"
    }
}
