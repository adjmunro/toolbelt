package nz.adjmunro.toolbelt.diffbase

import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.util.xmlb.annotations.Tag
import com.intellij.util.xmlb.annotations.XCollection

/**
 * The base picked for each branch of each Git root. It lives in the workspace file, which nobody commits.
 */
@Service(Service.Level.PROJECT)
@State(name = "ToolbeltDiffBase", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class DiffBaseStore : SerializablePersistentStateComponent<DiffBaseStore.Data>(Data()) {
    data class Data(
        /** Newest first. */
        @JvmField @field:XCollection(propertyElementName = "branches") val choices: List<Choice> = emptyList(),
        @JvmField @field:XCollection(propertyElementName = "recent") val recent: List<Recent> = emptyList(),
    )

    /** An empty [branch] stands for a detached `HEAD`. [base] is kept while [on] is false, so toggling brings it back. */
    @Tag("branch")
    data class Choice(
        @JvmField @field:Attribute val root: String = "",
        @JvmField @field:Attribute("name") val branch: String = "",
        @JvmField @field:Attribute val base: String = "",
        @JvmField @field:Attribute val on: Boolean = true,
    )

    @Tag("base")
    data class Recent(
        @JvmField @field:Attribute val root: String = "",
        @JvmField @field:Attribute val base: String = "",
    )

    val hasActiveBase: Boolean get() = state.choices.any { it.on }

    /** The base in use, or null when it is off. */
    fun active(root: String, branch: String?): Base? = find(root, branch)?.takeIf { it.on }?.let { Base.decode(it.base) }

    /** The base in use or, when it is off, the last one that was. */
    fun last(root: String, branch: String?): Base? = find(root, branch)?.let { Base.decode(it.base) }

    fun recent(root: String): List<Base> = state.recent.filter { it.root == root }.mapNotNull { Base.decode(it.base) }

    /** Branches of [root] that have a choice stored. */
    fun branches(root: String): Set<String> = state.choices.filter { it.root == root }.mapTo(HashSet()) { it.branch }

    fun turnOn(root: String, branch: String?, base: Base) {
        put(Choice(root, branch.orEmpty(), base.encode()))
        if (base !is Base.Commit && base !is Base.Branch) return
        updateState { data ->
            val (here, elsewhere) = data.recent.partition { it.root == root }
            val kept = here.filter { Base.decode(it.base) != base }.take(MAX_RECENT - 1)
            data.copy(recent = listOf(Recent(root, base.encode())) + kept + elsewhere)
        }
    }

    fun turnOff(root: String, branch: String?) {
        find(root, branch)?.takeIf { it.on }?.let { put(it.copy(on = false)) }
    }

    fun rename(root: String, from: String, to: String) {
        val choice = find(root, from) ?: return
        updateState { it.copy(choices = it.choices - choice) }
        put(choice.copy(branch = to))
    }

    private fun find(root: String, branch: String?): Choice? =
        state.choices.find { it.root == root && it.branch == branch.orEmpty() }

    private fun put(choice: Choice) = updateState { data ->
        val others = data.choices.filterNot { it.root == choice.root && it.branch == choice.branch }
        data.copy(choices = (listOf(choice) + others).take(MAX_BRANCHES))
    }

    companion object {
        /** Deleted branches keep their choice until it falls off the end. A deleted branch can come back. */
        const val MAX_BRANCHES: Int = 200
        const val MAX_RECENT: Int = 6

        fun getInstance(project: Project): DiffBaseStore = project.service()
    }
}
