package nz.adjmunro.toolbelt.diffbase

import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.UsefulTestCase
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** The small reader against databases written by the real SQLite. */
class SqliteTableTest : UsefulTestCase() {
    private lateinit var database: Path

    override fun setUp() {
        super.setUp()
        database = FileUtil.createTempDirectory("sqlite", null).toPath().resolve("a.db")
    }

    fun `test nulls, numbers, unicode and an empty table`() {
        BaseResolverTest.sqlite(
            database,
            "PRAGMA encoding='UTF-8'; CREATE TABLE other (x); CREATE TABLE t (id INTEGER PRIMARY KEY, a TEXT, b, \"c d\" TEXT);" +
                "INSERT INTO t VALUES (7, 'żółw', NULL, ''); INSERT INTO t (a, b) VALUES ('x', 12);",
        )
        val rows = SqliteTable.read(Files.readAllBytes(database), "t")
        assertEquals(listOf("żółw", "x"), rows.map { it["a"] })
        assertNull(rows[0]["b"])
        assertEquals("12", rows[1]["b"])
        assertEmpty(SqliteTable.read(Files.readAllBytes(database), "other"))
    }

    fun `test a table that spans many pages, with rows larger than a page`() {
        BaseResolverTest.sqlite(
            database,
            "CREATE TABLE t (name TEXT PRIMARY KEY, big TEXT);" +
                "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 3000)" +
                "INSERT INTO t SELECT 'branch-' || i, CASE WHEN i % 500 = 0 THEN printf('%.*c', 20000, 'x') || i ELSE i END FROM n;",
        )
        val rows = SqliteTable.read(Files.readAllBytes(database), "t").associate { it["name"] to it["big"] }
        assertEquals(3000, rows.size)
        assertEquals("1234", rows["branch-1234"])
        assertEquals("x".repeat(20000) + "2500", rows["branch-2500"])
    }

    fun `test a cut off file fails cleanly, and a missing table is empty`() {
        BaseResolverTest.sqlite(database, "CREATE TABLE t (name TEXT); INSERT INTO t VALUES ('a');")
        val bytes = Files.readAllBytes(database)
        assertTrue(isDamaged(bytes.copyOf(150)))
        assertTrue(isDamaged(ByteArray(0)))
        assertTrue(isDamaged(bytes.copyOf(bytes.size / 2)))
        assertEmpty(SqliteTable.read(bytes, "missing"))
    }

    /** An impossible length must not become an array of that size: an `OutOfMemoryError` gets past every catch. */
    fun `test damaged lengths fail cleanly`() {
        BaseResolverTest.sqlite(database, "CREATE TABLE t (name TEXT); INSERT INTO t VALUES ('abc');")
        val bytes = Files.readAllBytes(database)
        val page = 4096
        val cell = page + bytes[page + 8].toUByte().toInt() * 256 + bytes[page + 9].toUByte().toInt()
        // Length of the record, row ID, length of its header, type and length of the only value, the value.
        assertEquals(listOf(5, 1, 2, 19, 'a'.code), bytes.slice(cell until cell + 5).map { it.toInt() })
        // Either way an array of 2,147,483,647 bytes, more than Java can make however much memory there is.
        val record = byteArrayOf(0x87.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x7F)
        val value = byteArrayOf(0x90.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x0B)
        for ((at, huge) in listOf(cell to record, cell + 2 to record, cell + 3 to value)) {
            val damaged = bytes.copyOf()
            // The cell is the last thing in the page, so make room for the longer number.
            val moved = page + 2048
            bytes.copyInto(damaged, moved, cell, at)
            huge.copyInto(damaged, moved + at - cell)
            bytes.copyInto(damaged, moved + at - cell + huge.size, at + 1, page + 4096)
            // The record grew too, unless its length is what's damaged.
            if (at > cell) damaged[moved] = 9
            damaged[page + 8] = 8
            damaged[page + 9] = 0
            assertTrue("byte ${at - cell}", isDamaged(damaged))
        }
    }

    fun `test any damaged byte either fails cleanly or doesn't matter`() {
        BaseResolverTest.sqlite(
            database,
            "PRAGMA page_size=512; CREATE TABLE t (name TEXT, big TEXT);" +
                "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 30)" +
                "INSERT INTO t SELECT 'branch-' || i, CASE WHEN i = 7 THEN printf('%.*c', 1200, 'x') ELSE i END FROM n;",
        )
        val bytes = Files.readAllBytes(database)
        var failures = 0
        for (i in bytes.indices) for (value in listOf(0, 0x7F, 0x80, 0xFF)) {
            val damaged = bytes.copyOf()
            damaged[i] = value.toByte()
            if (isDamaged(damaged)) failures++
        }
        assertTrue("$failures", failures > 100)
    }

    private fun isDamaged(bytes: ByteArray): Boolean = try {
        SqliteTable.read(bytes, "t")
        false
    } catch (_: IOException) {
        true
    }
}
