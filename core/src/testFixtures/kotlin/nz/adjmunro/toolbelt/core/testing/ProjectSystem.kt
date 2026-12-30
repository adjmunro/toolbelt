package nz.adjmunro.toolbelt.core.testing

import com.android.tools.idea.projectsystem.ProjectSystemService
import com.intellij.openapi.project.Project
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.runInEdtAndWait

/**
 * Call it in `setUp`, as soon as there is a project. If Android Studio was asked for the project system while the project
 * was being set up, it could only guess, and it owes the project a change of its roots. It sends that when someone next
 * asks, which can be in the middle of a test: highlighting starts again, and the project is indexed again. It owes that
 * once at most, so after this there is none to come.
 */
fun settleProjectSystem(project: Project) {
    runInEdtAndWait {
        ProjectSystemService.getInstance(project).projectSystem
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }
    IndexingTestUtil.waitUntilIndexesAreReady(project)
}
