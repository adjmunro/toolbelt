package dev.toolbelt.diffbase

import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import git4idea.commands.GitCommand
import java.nio.file.Path

sealed interface Resolution {
    /** Compare with [commit]. [label] is short, for the widget. [reason] is a sentence for the tooltip. */
    data class Found(val commit: String, val label: String, val reason: String) : Resolution

    data class Missing(val reason: String) : Resolution
}

/**
 * Turns a [Base] into a commit, using only what is in the repository. It never fetches.
 *
 * [tip] is where the current branch ends. During a rebase that is still the old branch, not `HEAD`.
 */
class BaseResolver(private val git: GitCli, commonDir: Path, private val tip: String = "HEAD") {
    private val records = StackRecords(git, commonDir)

    /** The branch below the current one. [reason] completes "… because …". */
    data class Parent(val ref: String, val commit: String, val reason: String) {
        val name: String get() = Base.Branch(ref, Base.Mode.FORK).name
    }

    /** [branch] is the current one, or null when `HEAD` is detached. */
    @RequiresBackgroundThread
    fun resolve(base: Base, branch: String?): Resolution {
        val head = git.commit(tip)
        return when (base) {
            Base.Uncommitted -> {
                val last = git.commit("HEAD")
                if (last != null) Resolution.Found(last, "uncommitted", "Changes since the last commit.")
                else Resolution.Found(git.emptyTree(), "uncommitted", "There are no commits yet, so everything is new.")
            }

            is Base.Commit -> {
                val commit = git.commit(base.hash) ?: return Resolution.Missing("Commit ${base.title} is not in this repository.")
                val subject = if (base.subject.isEmpty()) "." else ": ${base.subject}"
                Resolution.Found(commit, base.title, "Changes since commit ${base.title}$subject")
            }

            is Base.Branch -> {
                val tip = git.commit(base.ref) ?: return Resolution.Missing("Branch ${base.name} does not exist any more.")
                if (base.mode == Base.Mode.DIRECT) {
                    return Resolution.Found(tip, base.title, "Differences from the tip of ${base.name}.")
                }
                val fork = head?.let { git.mergeBase(it, tip) }
                    ?: return Resolution.Missing("This branch has no history in common with ${base.name}.")
                Resolution.Found(fork, base.title, "Changes since this branch forked from ${base.name}.")
            }

            Base.StackParent -> {
                if (head == null) return Resolution.Missing("There are no commits yet.")
                val parent = parent(branch, head) ?: return Resolution.Missing("No branch to compare with was found.")
                Resolution.Found(parent.commit, parent.name, "Changes since the stack parent ${parent.name}, because ${parent.reason}.")
            }
        }
    }

    @RequiresBackgroundThread
    fun parent(branch: String?): Parent? = git.commit(tip)?.let { parent(branch, it) }

    private fun parent(branch: String?, head: String): Parent? {
        val refs = refs()
        if (branch != null) {
            recorded(records.graphite(branch), branch, head, refs, "Graphite has it as the parent")?.let { return it }
            recorded(records.ghStack(branch), branch, head, refs, "gh stack has it as the parent")?.let { return it }
        }
        val trunk = trunk(branch, head, refs)
        // Nothing is below the default branch. What it is compared with is its own remote copy.
        if (trunk != null && branch != null && (trunk.name == branch || trunk.ref.withoutRemote == branch)) return trunk
        return nearest(branch, head, trunk?.commit) ?: trunk
    }

    /**
     * A record can name a branch that is gone, which leaves the choice to the next rule.
     *
     * Once the parent is amended, its merge-base with `HEAD` is further down, and the parent's own changes
     * would show up as this branch's. The recorded commit is the right base then.
     */
    private fun recorded(record: StackRecords.Record?, branch: String, head: String, refs: Set<String>, reason: String): Parent? {
        if (record == null || record.parent == branch) return null
        val ref = refs.find { it == Base.LOCAL_PREFIX + record.parent }
            ?: refs.find { it.isRemote && it.withoutRemote == record.parent }
            ?: return null
        val fork = git.mergeBase(head, ref)
        val recorded = record.revision?.takeIf { git.isAncestor(it, head) && (fork == null || git.isAncestor(fork, it)) }
        return Parent(ref, recorded ?: fork ?: return null, reason)
    }

    /** The nearest local branch between [trunk] and `HEAD`. Older ones are leftovers that were merged long ago. */
    private fun nearest(branch: String?, head: String, trunk: String?): Parent? {
        val aboveTrunk = if (trunk == null) emptyArray() else arrayOf("--no-merged=$trunk")
        val candidates = git.read(
            GitCommand.FOR_EACH_REF, "--merged=$head", *aboveTrunk, "--format=%(objectname) %(refname)", Base.LOCAL_PREFIX,
        ).orEmpty().lines().filter { it.isNotEmpty() }.map { it.substringBefore(' ') to it.substringAfter(' ') }
            .filter { (_, ref) -> branch == null || ref != Base.LOCAL_PREFIX + branch }
        val below = candidates.filter { (commit, _) -> commit != head }
        // A branch at the same commit is the parent when this one is brand new. Otherwise it is a child or a copy.
        val same = if (below.size < candidates.size && branch != null && isUnchanged(branch)) candidates - below.toSet() else emptyList()
        val (commit, ref) = same.firstOrNull() ?: below.minByOrNull { (commit, _) -> distance(commit, head) } ?: return null
        return Parent(ref, commit, "it is the nearest local branch below this one")
    }

    /** True until the first commit on [branch]. Its log then only says where it was created. */
    private fun isUnchanged(branch: String): Boolean =
        git.read(GitCommand.REF_LOG, "show", "--no-show-signature", "--format=%H", Base.LOCAL_PREFIX + branch, "--")?.lines()?.count { it.isNotEmpty() } == 1

    private fun distance(from: String, to: String): Int =
        git.read(GitCommand.REV_LIST, "--count", "$from..$to")?.trim()?.toIntOrNull() ?: Int.MAX_VALUE

    /** The default branch. The local copy may be behind the remote one or ahead of it, so both count. */
    private fun trunk(branch: String?, head: String, refs: Set<String>): Parent? {
        val remoteHead = refs.filter { it.isRemote && it.endsWith("/HEAD") }.minByOrNull { if ("/origin/" in it) 0 else 1 }
            ?.let { git.read(GitCommand.REV_PARSE, "--symbolic-full-name", it)?.trim() }?.takeIf { it in refs }
        val name = remoteHead?.withoutRemote
            ?: COMMON_TRUNKS.find { Base.LOCAL_PREFIX + it in refs }
            ?: COMMON_TRUNKS.find { name -> refs.any { it.isRemote && it.withoutRemote == name } }
            ?: return null
        val local = (Base.LOCAL_PREFIX + name).takeIf { it in refs && name != branch }
        val remote = remoteHead ?: refs.find { it.isRemote && it.withoutRemote == name }
        val tips = listOfNotNull(local, remote).ifEmpty { return Parent(Base.LOCAL_PREFIX + name, head, "it is the default branch") }
        val commit = git.mergeBase(head, *tips.toTypedArray()) ?: return null
        return Parent(local ?: remote!!, commit, "it is the default branch")
    }

    private fun refs(): Set<String> =
        git.read(GitCommand.FOR_EACH_REF, "--format=%(refname)", Base.LOCAL_PREFIX, Base.REMOTE_PREFIX).orEmpty().lines()
            .filterTo(LinkedHashSet()) { it.isNotEmpty() }

    private val String.isRemote: Boolean get() = startsWith(Base.REMOTE_PREFIX)

    /** `refs/remotes/origin/feat/one` becomes `feat/one`. */
    private val String.withoutRemote: String get() = removePrefix(Base.REMOTE_PREFIX).substringAfter('/')

    companion object {
        private val COMMON_TRUNKS = listOf("develop", "main", "master", "trunk")
    }
}
