package dev.toolbelt.expectactual

import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.UIUtil
import javax.swing.JCheckBox

class SettingsPageTest : KmpTestCase() {
    fun `test each box changes its own setting once applied`() = runInEdtAndWait {
        val page = ExpectActualConfigurable()
        try {
            val boxes = UIUtil.findComponentsOfType(page.createComponent(), JCheckBox::class.java)
            page.reset()
            assertEquals(listOf(true, true, true), values())
            for (index in 0..2) {
                boxes[index].doClick()
                assertTrue(page.isModified)
                assertTrue("nothing changes before Apply", values()[index])
                page.apply()
                assertEquals(List(3) { it > index }, values())
            }
        } finally {
            page.disposeUIResources()
        }
    }

    private fun values() = with(ExpectActualSettings.getInstance()) { listOf(gutterIcons, inspection, testSourceSets) }
}
