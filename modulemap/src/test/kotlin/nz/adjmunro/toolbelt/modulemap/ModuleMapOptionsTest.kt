package nz.adjmunro.toolbelt.modulemap

import com.intellij.openapi.util.JDOMUtil
import com.intellij.testFramework.UsefulTestCase
import com.intellij.util.xmlb.XmlSerializer

class ModuleMapOptionsTest : UsefulTestCase() {
    fun `test the option to show tests survives being saved`() {
        val saved = JDOMUtil.write(XmlSerializer.serialize(ModuleMapSettings.Data(showTests = true)))
        assertTrue(XmlSerializer.deserialize(JDOMUtil.load(saved), ModuleMapSettings.Data::class.java).showTests)
    }
}
