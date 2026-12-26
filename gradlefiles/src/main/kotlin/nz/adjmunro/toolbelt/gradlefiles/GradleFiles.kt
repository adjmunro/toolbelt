package nz.adjmunro.toolbelt.gradlefiles

import com.intellij.openapi.application.ReadConstraint
import com.intellij.openapi.application.constrainedReadAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import nz.adjmunro.toolbelt.gradlemodel.linkedGradleRoots

/** Reads the Gradle files of a project. */
@Service(Service.Level.PROJECT)
internal class GradleFiles(private val project: Project) {
    suspend fun read(): List<BuildFiles> = constrainedReadAction(ReadConstraint.withDocumentsCommitted(project)) { readGradleFiles(project) }

    suspend fun isAvailable(): Boolean = readAction { linkedGradleRoots(project).isNotEmpty() }

    companion object {
        fun getInstance(project: Project): GradleFiles = project.service()
    }
}
