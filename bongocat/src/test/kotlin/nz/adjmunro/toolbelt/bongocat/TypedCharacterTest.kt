package nz.adjmunro.toolbelt.bongocat

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.editor.actionSystem.TypedActionHandler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.classfile.ClassFile
import java.lang.classfile.ClassModel
import java.lang.classfile.instruction.LoadInstruction
import java.lang.constant.ConstantDescs
import java.util.zip.ZipFile

/**
 * The cat must not know which key was typed. A test that types and looks for the letters would miss a new
 * place to keep them, so this reads the compiled classes instead: the one method that is given the character
 * never loads it, and nothing else in the module is given one.
 */
class TypedCharacterTest {
    private val classes: List<ClassModel> = run {
        val jar = PathManager.getJarForClass(BongoCatTypingListener::class.java)!!
        ZipFile(jar.toFile()).use { zip ->
            zip.stream().filter { it.name.endsWith(".class") }.map { ClassFile.of().parse(zip.getInputStream(it).readAllBytes()) }.toList()
        }
    }

    @Test
    fun `the typed character is never read`() {
        val takeACharacter = classes.flatMap { type ->
            type.methods().filter { ConstantDescs.CD_char in it.methodTypeSymbol().parameterList() }
        }
        assertEquals(listOf("afterEditorTyping"), takeACharacter.map { it.methodName().stringValue() })

        val slots = takeACharacter.single().code().get().elementList().filterIsInstance<LoadInstruction>().map { it.slot() }
        assertTrue("the method does something", slots.isNotEmpty())
        assertEquals("slot 1 is the character", emptyList<Int>(), slots.filter { it == 1 })
    }

    @Test
    fun `nothing else in the module listens for keys or reads the text`() {
        val forbidden = listOf(
            TypedActionHandler::class.java.name,
            "java.awt.event.KeyEvent",
            "java.awt.event.KeyListener",
            "java.awt.event.InputMethodEvent",
            "java.awt.event.AWTEventListener",
            "com.intellij.ide.IdeEventQueue",
            "com.intellij.openapi.editor.Document",
            "com.intellij.openapi.editor.event.DocumentListener",
        ).map { it.replace('.', '/') }

        val used = classes.flatMap { type ->
            type.constantPool().filterIsInstance<java.lang.classfile.constantpool.ClassEntry>().map { it.asInternalName() }
        }

        assertEquals(emptyList<String>(), used.filter { it in forbidden })
    }
}
