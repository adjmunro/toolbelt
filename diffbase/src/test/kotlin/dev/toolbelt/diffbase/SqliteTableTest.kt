package dev.toolbelt.diffbase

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

    private fun isDamaged(bytes: ByteArray): Boolean = try {
        SqliteTable.read(bytes, "t")
        false
    } catch (_: IOException) {
        true
    }
}
