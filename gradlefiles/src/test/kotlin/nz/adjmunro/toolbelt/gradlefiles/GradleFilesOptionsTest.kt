package nz.adjmunro.toolbelt.gradlefiles

import com.intellij.openapi.util.JDOMUtil
import com.intellij.testFramework.UsefulTestCase
import com.intellij.util.xmlb.XmlSerializer

class GradleFilesOptionsTest : UsefulTestCase() {
    fun `test the follow option survives being saved`() {
        val saved = JDOMUtil.write(XmlSerializer.serialize(GradleFilesSettings.Data(followEditor = false)))
        assertFalse(XmlSerializer.deserialize(JDOMUtil.load(saved), GradleFilesSettings.Data::class.java).followEditor)
    }

    fun `test a row that doesn't fit keeps the part that differs`() {
        assertEquals("\u2026:login", shorten(":feature:login", keepEnd = true) { it.length <= 7 })
        assertEquals("gradle\u2026", shorten("gradle-wrapper.properties", keepEnd = false) { it.length <= 7 })
        assertEquals("\u2026", shorten(":app", keepEnd = true) { false })
    }
}
