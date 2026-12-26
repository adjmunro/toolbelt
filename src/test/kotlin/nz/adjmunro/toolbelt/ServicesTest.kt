package nz.adjmunro.toolbelt

import com.intellij.openapi.components.Service
import java.lang.reflect.Modifier
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile
import junit.framework.TestCase

/** Mistakes that only show when the IDE creates a service, which a test that replaces the service never sees. */
class ServicesTest : TestCase() {
    fun `test every light service is final`() {
        val services = classNames().map { Class.forName(it, false, javaClass.classLoader) }.filter { it.isAnnotationPresent(Service::class.java) }
        assertTrue("found only ${services.size}", services.size > 10)
        assertEquals(emptyList<String>(), services.filterNot { Modifier.isFinal(it.modifiers) }.map { it.name })
    }

    /** All of ours, from the folders or jars that hold each module's XML. */
    private fun classNames(): List<String> = (System.getProperty("toolbelt.features").split(",") + "gradlemodel").flatMap { module ->
        val feature = "nz/adjmunro/toolbelt/$module"
        val root = checkNotNull(javaClass.classLoader.getResource(feature)) { "No classes for $module" }
        val files = if (root.protocol == "jar") {
            ZipFile(Path.of(URI(root.path.substringBefore("!"))).toFile()).use { jar ->
                jar.entries().asSequence().map { it.name }.filter { it.startsWith("$feature/") }.toList()
            }
        } else {
            val folder = Path.of(root.toURI())
            Files.walk(folder).use { files -> files.map { "$feature/${folder.relativize(it)}" }.toList() }
        }
        files.filter { it.endsWith(".class") }.map { it.removeSuffix(".class").replace('/', '.') }
    }
}
