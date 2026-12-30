package nz.adjmunro.toolbelt.expectactual

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import nz.adjmunro.toolbelt.core.testing.JvmProjectDescriptor
import nz.adjmunro.toolbelt.core.testing.settleProjectSystem

/** An Android-only or plain JVM project should not notice the feature. */
class NotMultiplatformTest : BasePlatformTestCase() {
    override fun getProjectDescriptor() = JvmProjectDescriptor
    override fun runInDispatchThread() = false

    override fun setUp() {
        super.setUp()
        settleProjectSystem(project)
    }

    fun `test no source sets, no warning and no icon`() {
        myFixture.enableInspections(MissingActualInspection())
        myFixture.configureByText("A.kt", "package a\nexpect fun a()")

        assertTrue(runReadActionBlocking { SourceSetGraph.get(project).isEmpty })
        assertEmpty(myFixture.doHighlighting().filter { it.inspectionToolId == "ToolbeltMissingActual" })
        assertEmpty(myFixture.findAllGutters().filter { it.icon is CoverageIcon })
    }

    fun `test the tool window stays hidden`() = timeoutRunBlocking {
        assertFalse(ExpectActualToolWindowFactory().shouldBeAvailable(project))
        assertFalse(ExpectActualAvailability.getInstance(project).isAvailable())
    }

    fun `test a project that was multiplatform keeps the window until a sync proves otherwise`() = timeoutRunBlocking {
        val availability = ExpectActualAvailability(project)
        PropertiesComponent.getInstance(project).setValue(ExpectActualAvailability.WAS_MULTIPLATFORM, true)

        try {
            assertTrue(availability.isAvailable())
            val model = ExpectActualModel(project, testRootDisposable)
            model.update()
            assertEquals(ExpectActualState.Phase.NOT_SYNCED, model.state.value.phase)
            assertEmpty(model.state.value.rows)

            availability.recheck(imported = true)
            assertFalse(availability.isAvailable())
        } finally {
            // The light project is shared, and so is what it remembers.
            PropertiesComponent.getInstance(project).unsetValue(ExpectActualAvailability.WAS_MULTIPLATFORM)
        }
    }
}
