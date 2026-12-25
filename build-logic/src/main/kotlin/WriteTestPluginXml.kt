import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

/** Writes the plugin.xml a module's tests run with. Keep the header in step with the root plugin.xml. */
@CacheableTask
abstract class WriteTestPluginXml : DefaultTask() {
    @get:Input
    abstract val includes: ListProperty<String>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun write() {
        val xml = buildString {
            appendLine("""<idea-plugin xmlns:xi="http://www.w3.org/2001/XInclude">""")
            appendLine("""  <id>nz.adjmunro.toolbelt</id>""")
            appendLine("""  <name>Toolbelt</name>""")
            appendLine("""  <vendor>Toolbelt</vendor>""")
            appendLine("""  <depends>com.intellij.modules.platform</depends>""")
            appendLine("""  <depends>org.jetbrains.kotlin</depends>""")
            appendLine("""  <extensions defaultExtensionNs="org.jetbrains.kotlin">""")
            appendLine("""    <supportsKotlinPluginMode supportsK2="true"/>""")
            appendLine("""  </extensions>""")
            includes.get().forEach { appendLine("""  <xi:include href="/META-INF/toolbelt-$it.xml"/>""") }
            appendLine("""</idea-plugin>""")
        }
        outputDirectory.file("META-INF/plugin.xml").get().asFile.apply {
            parentFile.mkdirs()
            writeText(xml)
        }
    }
}
