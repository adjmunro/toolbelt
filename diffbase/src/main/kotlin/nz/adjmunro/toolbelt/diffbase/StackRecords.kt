package nz.adjmunro.toolbelt.diffbase

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.diagnostic.logger
import git4idea.commands.GitCommand
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * What stacking tools wrote down about a branch's parent. It reads their files and refs. It never runs `gt`
 * or `gh`, which are slow, may update themselves and may ask to log in.
 */
class StackRecords(private val git: GitCli, private val commonDir: Path) {
    /** [revision] is the parent's commit that the branch was last put on top of. */
    data class Record(val parent: String, val revision: String?)

    /** Graphite 1.8 has a database in the shared Git folder. Older versions have a JSON blob per branch. */
    fun graphite(branch: String): Record? = readQuietly {
        val database = commonDir.resolve(GRAPHITE_DATABASE)
        if (Files.isRegularFile(database)) {
            // Recent changes are in the log next to it, which this reader doesn't know. An old parent is worse than none.
            val log = commonDir.resolve("$GRAPHITE_DATABASE-wal")
            if (Files.exists(log) && Files.size(log) > 0) throw IOException("$database has changes in a write-ahead log")
            checkSize(database)
            val row = SqliteTable.read(Files.readAllBytes(database), "branch_metadata").find { it["branch_name"] == branch }
            record(row?.get("parent_branch_name"), row?.get("parent_branch_revision"))
        } else {
            val json = git.read(GitCommand.CAT_FILE, "blob", "refs/branch-metadata/$branch")?.let(::parse)
            record(json?.text("parentBranchName"), json?.text("parentBranchRevision"))
        }
    }

    /** `gh stack` has one JSON file that lists each stack from the bottom up. */
    fun ghStack(branch: String): Record? = readQuietly {
        val file = commonDir.resolve(GH_STACK_FILE)
        if (!Files.isRegularFile(file)) return@readQuietly null
        checkSize(file)
        val stacks = parse(Files.readString(file))?.getAsJsonArray("stacks") ?: return@readQuietly null
        for (stack in stacks) {
            val branches = stack.asJsonObject.getAsJsonArray("branches").map { it.asJsonObject }
            val index = branches.indexOfFirst { it.text("branch") == branch }
            if (index < 0) continue
            // A merged branch is part of the trunk by now, so the parent is the next one down.
            val below = branches.take(index).lastOrNull { !it.isMerged }
            val parent = below?.text("branch") ?: stack.asJsonObject.getAsJsonObject("trunk")?.text("branch")
            // The recorded commit belongs to the branch right below, merged or not.
            return@readQuietly record(parent, branches[index].text("base").takeIf { below == branches.getOrNull(index - 1) })
        }
        null
    }

    /** A few hundred bytes per branch is normal. Anything this large is damaged or something else altogether. */
    private fun checkSize(file: Path) {
        if (Files.size(file) > MAX_SIZE) throw IOException("$file is too large")
    }

    private val JsonObject.isMerged: Boolean
        get() = getAsJsonObject("pullRequest")?.get("merged")?.asBoolean == true

    private fun record(parent: String?, revision: String?): Record? =
        if (parent.isNullOrEmpty()) null else Record(parent, revision?.ifEmpty { null })

    private fun parse(text: String): JsonObject? = JsonParser.parseString(text).takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.text(name: String): String? = get(name)?.takeIf { it.isJsonPrimitive }?.asString

    /** These are other tools' private files, so a new format must only cost us the hint. */
    private fun readQuietly(read: () -> Record?): Record? = try {
        read()
    } catch (e: IOException) {
        LOG.info("Can't read a stack record in $commonDir", e)
        null
    } catch (e: RuntimeException) {
        LOG.info("Unexpected stack record in $commonDir", e)
        null
    }

    companion object {
        private val LOG = logger<StackRecords>()

        const val GRAPHITE_DATABASE: String = ".graphite_metadata.db"
        const val GH_STACK_FILE: String = "gh-stack"
        private const val MAX_SIZE = 32L * 1024 * 1024

        /** True for a file in the shared Git folder that can change what the records say. */
        fun isRecord(name: String): Boolean = name.startsWith(GRAPHITE_DATABASE) || name == GH_STACK_FILE
    }
}
