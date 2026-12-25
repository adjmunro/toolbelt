package dev.toolbelt.diffbase

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.Charset

/**
 * Reads the text columns of one table straight from an SQLite file.
 *
 * Graphite keeps its records in such a file. The IDE has an SQLite library, but it is internal and sits in
 * a module a plugin of this kind can't reach. Bundling a native library to read two columns is worse than
 * these few lines. The format is frozen: https://www.sqlite.org/fileformat2.html
 */
class SqliteTable private constructor(private val file: ByteBuffer) {
    private val pageSize = file.getShort(16).toInt().and(0xFFFF).let { if (it == 1) 65536 else it }
    private val usable = pageSize - (file.get(20).toInt() and 0xFF)
    private val charset: Charset = when (file.getInt(56)) {
        2 -> Charsets.UTF_16LE
        3 -> Charsets.UTF_16BE
        else -> Charsets.UTF_8
    }

    private var unread = file.capacity().toLong()

    private fun read(table: String): List<Map<String, String?>> {
        val schema = rows(1).find { it.getOrNull(0) == "table" && it.getOrNull(1) == table } ?: return emptyList()
        val rootPage = schema[3]?.toIntOrNull() ?: return emptyList()
        val columns = columns(schema[4].orEmpty())
        return rows(rootPage).map { values -> columns.withIndex().associate { (i, name) -> name to values.getOrNull(i) } }
    }

    private fun rows(rootPage: Int): List<List<String?>> {
        val rows = ArrayList<List<String?>>()
        val pages = ArrayDeque(listOf(rootPage))
        var visited = 0
        while (pages.isNotEmpty()) {
            if (++visited > file.capacity() / pageSize) throw IOException("The pages form a loop")
            val page = pages.removeFirst()
            val start = (page - 1) * pageSize
            val header = if (page == 1) FILE_HEADER else start
            val cells = file.getShort(header + 3).toInt() and 0xFFFF
            when (val type = file.get(header).toInt()) {
                LEAF -> repeat(cells) { rows += record(payload(start + cell(header + 8, it))) }
                INTERIOR -> {
                    val children = List(cells) { file.getInt(start + cell(header + 12, it)) } + file.getInt(header + 8)
                    pages.addAll(0, children)
                }
                else -> throw IOException("Page $page has type $type, which is not a table")
            }
        }
        return rows
    }

    private fun cell(pointers: Int, index: Int): Int = file.getShort(pointers + index * 2).toInt() and 0xFFFF

    /** A long record keeps its start in the page and the rest in a chain of overflow pages. */
    private fun payload(cell: Int): ByteBuffer {
        val input = file.duplicate().position(cell)
        val length = varint(input)
        // Records don't share bytes, so together they are never larger than the file. A damaged length would
        // otherwise ask for gigabytes, and running out of memory is not an exception anyone catches.
        if (length < 0 || length > unread) throw IOException("A record of $length bytes doesn't fit in the file")
        unread -= length
        val size = length.toInt()
        varint(input) // the row ID
        val most = usable - 35
        val least = (usable - 12) * 32 / 255 - 23
        val wanted = least + (size - least) % (usable - 4)
        val local = if (size <= most) size else if (wanted <= most) wanted else least
        val payload = ByteArray(size)
        input.get(payload, 0, local)
        var done = local
        var next = if (done < size) input.getInt() else 0
        while (done < size) {
            if (next == 0) throw IOException("A record ends early")
            input.position((next - 1) * pageSize)
            next = input.getInt()
            val count = minOf(size - done, usable - 4)
            input.get(payload, done, count)
            done += count
        }
        return ByteBuffer.wrap(payload)
    }

    private fun record(payload: ByteBuffer): List<String?> {
        val headerEnd = varint(payload)
        if (headerEnd !in 0..payload.capacity()) throw IOException("A header of $headerEnd bytes doesn't fit in its record")
        val types = ArrayList<Long>()
        while (payload.position() < headerEnd) types += varint(payload)
        return types.map { type ->
            val size = when {
                type >= 12 -> (type - 12) / 2
                type == 5L -> 6
                type == 6L || type == 7L -> 8
                type in 1..4 -> type
                else -> 0
            }
            if (size > payload.remaining()) throw IOException("A value of $size bytes doesn't fit in its record")
            val bytes = ByteArray(size.toInt()).also(payload::get)
            when {
                type >= 13 && type % 2 == 1L -> String(bytes, charset)
                type == 8L -> "0"
                type == 9L -> "1"
                type in 1..6 -> bytes.drop(1).fold(bytes[0].toLong()) { value, byte -> (value shl 8) or (byte.toLong() and 0xFF) }.toString()
                else -> null
            }
        }
    }

    private fun varint(input: ByteBuffer): Long {
        var value = 0L
        repeat(8) {
            val byte = input.get().toInt()
            value = (value shl 7) or (byte and 0x7F).toLong()
            if (byte >= 0) return value
        }
        return (value shl 8) or (input.get().toLong() and 0xFF)
    }

    companion object {
        private const val FILE_HEADER = 100
        private const val LEAF = 0x0D
        private const val INTERIOR = 0x05
        private val MAGIC = "SQLite format 3\u0000".toByteArray()

        /** The rows of [table] by column name. Throws [IOException] for anything it can't make sense of. */
        @Throws(IOException::class)
        fun read(bytes: ByteArray, table: String): List<Map<String, String?>> {
            if (bytes.size < FILE_HEADER || !bytes.copyOf(MAGIC.size).contentEquals(MAGIC)) throw IOException("Not an SQLite file")
            try {
                return SqliteTable(ByteBuffer.wrap(bytes)).read(table)
            } catch (e: RuntimeException) {
                // Offsets that point outside the file: it is damaged, or was being written while we read it.
                throw IOException("Damaged SQLite file", e)
            }
        }

        /** Column names from a `CREATE TABLE` statement, which is where SQLite itself keeps them. */
        private fun columns(sql: String): List<String> {
            val names = ArrayList<String>()
            var depth = 0
            val current = StringBuilder()
            for (char in sql.substringAfter('(', "").substringBeforeLast(')')) {
                if (char == '(') depth++
                if (char == ')') depth--
                if (char == ',' && depth == 0) {
                    names += current.toString()
                    current.clear()
                } else {
                    current.append(char)
                }
            }
            names += current.toString()
            return names.map { it.trim().substringBefore(' ').trim('"', '`', '[', ']') }
        }
    }
}
