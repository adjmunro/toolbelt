package nz.adjmunro.toolbelt.mismatch

import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import java.awt.Point
import java.awt.event.MouseEvent

/** Finds the inlay under the mouse the way the editor does. A headless IDE can't show the tooltip itself. */
class TooltipTest : MismatchTestCase() {
    fun `test only a mouse over the hint asks for a tooltip`() {
        open("val a: Int = \"a\"")
        val (over, before) = runInEdtAndGet {
            val bounds = MismatchInlays.inlays(myFixture.editor).single().bounds!!
            Point(bounds.x + bounds.width / 2, bounds.y + 2) to Point(bounds.x - 5, bounds.y + 2)
        }
        move(over)
        assertTrue(MismatchTooltip.active)
        move(before)
        assertFalse(MismatchTooltip.active)
    }

    private fun move(point: Point) = runInEdtAndWait {
        val editor = myFixture.editor as EditorImpl
        val event = MouseEvent(editor.contentComponent, MouseEvent.MOUSE_MOVED, 0, 0, point.x, point.y, 0, false)
        editor.contentComponent.dispatchEvent(event)
    }
}
