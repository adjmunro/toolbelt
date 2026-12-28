import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/** One version's part of CHANGELOG.md, without its heading. */
fun changelogSection(changelog: String, version: String): String {
    val lines = changelog.lines()
    val start = lines.indexOfFirst { it.startsWith("## ") && it.removePrefix("## ").substringBefore(" ") == version }
    require(start >= 0) { "CHANGELOG.md has no \"## $version\" section. Add one before you change the version." }
    return lines.drop(start + 1).takeWhile { !it.startsWith("## ") }.joinToString("\n").trim()
        .also { require(it.isNotEmpty()) { "The \"## $version\" section of CHANGELOG.md is empty." } }
}

/** Enough Markdown for change notes: paragraphs, "###" headings, "- " lists, bold, code and links. */
fun changelogHtml(markdown: String): String {
    fun inline(text: String) = text.escaped()
        .replace(Regex("`([^`]+)`"), "<code>$1</code>")
        .replace(Regex("""\*\*([^*]+)\*\*"""), "<b>$1</b>")
        .replace(Regex("""\[([^\]]+)]\(([^)]+)\)"""), """<a href="$2">$1</a>""")

    val html = StringBuilder()
    var isList = false
    for (line in markdown.lines().filter(String::isNotBlank)) {
        val isItem = line.startsWith("- ")
        if (isItem != isList) html.appendLine(if (isItem) "<ul>" else "</ul>")
        isList = isItem
        html.appendLine(
            when {
                isItem -> "<li>${inline(line.removePrefix("- "))}</li>"
                line.startsWith("### ") -> "<h3>${inline(line.removePrefix("### "))}</h3>"
                else -> "<p>${inline(line)}</p>"
            },
        )
    }
    if (isList) html.appendLine("</ul>")
    return html.toString()
}

/** Here and not in the build script, because the configuration cache can't store a lambda that belongs to a script. */
fun changeNotesOf(changelog: Provider<String>, version: String): Provider<String> = changelog.map { changelogHtml(changelogSection(it, version)) }

private fun String.escaped() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/** Everything a GitHub release needs: the zip, its notes, and the list that an IDE reads to install and update from. */
@DisableCachingByDefault(because = "It only copies and writes small files")
abstract class ReleaseFiles : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val archive: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val changelog: RegularFileProperty

    @get:Input
    abstract val version: Property<String>

    @get:Input
    abstract val sinceBuild: Property<String>

    /** Where the repository is on GitHub. */
    @get:Input
    abstract val repository: Property<String>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun write() {
        val folder = outputDirectory.get().asFile
        folder.deleteRecursively()
        folder.mkdirs()
        val zip = archive.get().asFile
        zip.copyTo(folder.resolve(zip.name))
        val notes = changelogSection(changelog.get().asFile.readText(), version.get())
        folder.resolve("notes.md").writeText(notes + "\n")
        folder.resolve("updatePlugins.xml").writeText(
            """
            |<?xml version="1.0" encoding="UTF-8"?>
            |<!-- Android Studio and other JetBrains IDEs read this list. See "Install" in the README. -->
            |<plugins>
            |  <plugin id="nz.adjmunro.toolbelt" version="${version.get()}" url="${repository.get()}/releases/download/v${version.get()}/${zip.name}">
            |    <name>Toolbelt</name>
            |    <vendor>Adam Munro</vendor>
            |    <idea-version since-build="${sinceBuild.get()}"/>
            |    <description><![CDATA[<p>Small editor, Git, Gradle and Kotlin helpers in one plugin.</p>]]></description>
            |    <change-notes><![CDATA[${changelogHtml(notes)}]]></change-notes>
            |  </plugin>
            |</plugins>
            |
            """.trimMargin(),
        )
    }
}
