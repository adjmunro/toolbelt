package nz.adjmunro.toolbelt.diffbase

/** What the user picked to compare with. [BaseResolver] turns it into a commit. */
sealed interface Base {
    /** `HEAD`. */
    data object Uncommitted : Base

    /** The branch below this one, worked out afresh each time. */
    data object StackParent : Base

    data class Commit(val hash: String, val subject: String = "") : Base {
        // The subject is only for display. Without this, a recent base would show up twice.
        override fun equals(other: Any?): Boolean = other is Commit && other.hash == hash

        override fun hashCode(): Int = hash.hashCode()
    }

    /** [ref] is a full name such as `refs/heads/feat/one`, so a local `origin/x` can't be mistaken for a remote one. */
    data class Branch(val ref: String, val mode: Mode) : Base {
        val isRemote: Boolean get() = ref.startsWith(REMOTE_PREFIX)

        val name: String get() = ref.removePrefix(LOCAL_PREFIX).removePrefix(REMOTE_PREFIX)
    }

    enum class Mode {
        /** From the merge-base with `HEAD`, so work others did on that branch since then stays out. */
        FORK,

        /** From the branch's tip, to compare two parallel branches. */
        DIRECT,
    }

    /** One line of text for workspace.xml. */
    fun encode(): String = when (this) {
        Uncommitted -> "uncommitted"
        StackParent -> "stack"
        is Commit -> "commit $hash $subject".trimEnd()
        is Branch -> "${mode.name.lowercase()} $ref"
    }

    val title: String
        get() = when (this) {
            Uncommitted -> "Uncommitted changes"
            StackParent -> "Stack parent"
            is Commit -> hash.take(SHORT_HASH)
            is Branch -> if (mode == Mode.DIRECT) "$name (direct)" else name
        }

    companion object {
        const val LOCAL_PREFIX: String = "refs/heads/"
        const val REMOTE_PREFIX: String = "refs/remotes/"
        const val SHORT_HASH: Int = 8

        fun local(name: String, mode: Mode = Mode.FORK): Branch = Branch(LOCAL_PREFIX + name, mode)

        fun remote(name: String, mode: Mode = Mode.FORK): Branch = Branch(REMOTE_PREFIX + name, mode)

        /** Null for text this version doesn't know, so an old or edited workspace file can't break the project. */
        fun decode(text: String): Base? {
            val parts = text.split(' ', limit = 3)
            val argument = parts.getOrNull(1)?.takeIf { it.isNotEmpty() }
            return when (parts[0]) {
                "uncommitted" -> Uncommitted
                "stack" -> StackParent
                "commit" -> argument?.let { Commit(it, parts.getOrElse(2) { "" }) }
                "fork" -> argument?.let { Branch(it, Mode.FORK) }
                "direct" -> argument?.let { Branch(it, Mode.DIRECT) }
                else -> null
            }
        }
    }
}
