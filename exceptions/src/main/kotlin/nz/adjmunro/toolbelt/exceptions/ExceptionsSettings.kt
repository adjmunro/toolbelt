package nz.adjmunro.toolbelt.exceptions

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.util.xmlb.annotations.XCollection

enum class UncheckedMode(val label: String) {
    NEVER("Never"),
    DECLARED("When declared with @Throws or throws"),
    DECLARED_OR_THROWN("When declared or thrown"),
}

/** The options that follow the user from project to project. */
@Service
@State(name = "ToolbeltCheckedExceptions", storages = [Storage("toolbelt.xml")])
class ExceptionsSettings : SerializablePersistentStateComponent<ExceptionsSettings.Data>(Data()) {
    // Without @Attribute the platform skips read-only fields and saves nothing.
    data class Data(
        @JvmField @field:Attribute val unchecked: UncheckedMode = UncheckedMode.NEVER,
        @JvmField @field:Attribute val checkTests: Boolean = false,
        @JvmField @field:Attribute val importedCsense: Boolean = false,
    )

    var unchecked: UncheckedMode
        get() = state.unchecked
        set(value) {
            updateState { it.copy(unchecked = value) }
        }

    var checkTests: Boolean
        get() = state.checkTests
        set(value) {
            updateState { it.copy(checkTests = value) }
        }

    /** First use. Csense only stored an option that differed from its default, which was `true` for both. */
    override fun noStateLoaded() {
        val csense = PropertiesComponent.getInstance()
        loadState(
            Data(
                unchecked = if (csense.getBoolean(IGNORE_RUNTIME, true)) UncheckedMode.NEVER else UncheckedMode.DECLARED_OR_THROWN,
                checkTests = !csense.getBoolean(IGNORE_TESTS, true),
                importedCsense = true,
            ),
        )
    }

    companion object {
        private const val IGNORE_RUNTIME = "CsenseCheckedExceptionKotlinV2ignoreRuntimeExceptions"
        private const val IGNORE_TESTS = "CsenseCheckedExceptionKotlinV2ignoreTestExceptions"

        fun getInstance(): ExceptionsSettings = service()
    }
}

/** Every `runBlocking` and `Thread.sleep` declares it. In the list where the user can see it and take it out. */
private val DEFAULT_IGNORED = listOf("java.lang.InterruptedException")

/** Kept in `.idea`, so a team can commit it. */
@Service(Service.Level.PROJECT)
@State(name = "ToolbeltIgnoredExceptions", storages = [Storage("toolbeltExceptions.xml")])
class IgnoredExceptions : SerializablePersistentStateComponent<IgnoredExceptions.Data>(Data()) {
    data class Data(
        @JvmField
        @field:XCollection(propertyElementName = "ignored", elementName = "exception", valueAttributeName = "name")
        val patterns: List<String> = DEFAULT_IGNORED,
    )

    var patterns: List<String>
        get() = state.patterns
        set(value) {
            updateState { Data(value) }
        }

    fun add(pattern: String) {
        updateState { if (pattern in it.patterns) it else Data(it.patterns + pattern) }
    }

    companion object {
        fun getInstance(project: Project): IgnoredExceptions = project.service()
    }
}

internal fun recheckOpenFiles() {
    ProjectManager.getInstance().openProjects.forEach(::recheckOpenFiles)
}

internal fun recheckOpenFiles(project: Project) {
    if (!project.isDisposed) DaemonCodeAnalyzer.getInstance(project).restart("Checked exceptions settings changed")
}
