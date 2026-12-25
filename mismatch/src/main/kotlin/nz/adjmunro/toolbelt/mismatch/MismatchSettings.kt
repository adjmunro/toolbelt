package nz.adjmunro.toolbelt.mismatch

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.ProjectManager
import com.intellij.util.xmlb.annotations.OptionTag

@Service
@State(name = "ToolbeltMismatch", storages = [Storage("toolbelt.xml")])
class MismatchSettings : SerializablePersistentStateComponent<MismatchSettings.Data>(Data()) {
    // Without the annotation the serialiser skips final fields, and nothing would be saved.
    data class Data(
        /** Show a hint when the only problem is that a value may be null, or may not. */
        @JvmField @field:OptionTag val nullability: Boolean = true,
        /** `Result<T: …>` rather than `Result<…>`. */
        @JvmField @field:OptionTag val nameParameters: Boolean = true,
        /** In characters, for all the hints on one line together. */
        @JvmField @field:OptionTag val maxLength: Int = 80,
    )

    fun update(data: Data) {
        if (data == state) return
        updateState { data }
        rerunHighlighting()
    }

    companion object {
        val LENGTHS: IntRange = 30..300

        fun getInstance(): MismatchSettings = service()

        fun rerunHighlighting() {
            for (project in ProjectManager.getInstance().openProjects) {
                DaemonCodeAnalyzer.getInstance(project).restart("Toolbelt mismatch hints changed")
            }
        }
    }
}
