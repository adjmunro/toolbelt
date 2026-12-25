package nz.adjmunro.toolbelt.brackets

import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.search.GlobalSearchScope
import nz.adjmunro.toolbelt.core.testing.JvmProjectDescriptor

/** Library classes without sources open as decompiled, read-only text. */
class CompiledFileTest : BracketsTestCase() {
    override fun getProjectDescriptor() = JvmProjectDescriptor

    fun `test a Java class file`() {
        val type = JavaPsiFacade.getInstance(project).findClass("java.util.Iterator", GlobalSearchScope.allScope(project))!!
        myFixture.openFileInEditor(type.containingFile.virtualFile)
        myFixture.doHighlighting()

        val text = coloured()
        assertTrue(text, "interface Iterator<1E>1 {1" in text)
        assertNotEmpty(guides())
    }
}
