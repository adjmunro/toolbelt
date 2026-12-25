package nz.adjmunro.toolbelt.diffbase

/** Git LFS commits a short text in place of a large file. */
object GitLfs {
    private val START = "version https://git-lfs.github.com/spec/".toByteArray()
    private const val LONGEST = 1024

    fun isPointer(bytes: ByteArray): Boolean =
        bytes.size <= LONGEST && bytes.size > START.size && START.indices.all { bytes[it] == START[it] }
}
