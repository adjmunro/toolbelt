package nz.adjmunro.toolbelt.catalogs

import junit.framework.TestCase

class VersionsTest : TestCase() {
    fun `test orders versions the way Gradle does`() {
        val ascending = listOf(
            "1.0-dev", "1.0-alpha01", "1.0-alpha2", "1.0-beta1", "1.0-rc1", "1.0-SNAPSHOT", "1.0", "1.0.1", "1.2", "1.10", "2.0.0-RC1", "2.0.0",
        )
        assertEquals(ascending, ascending.shuffled(java.util.Random(7)).sortedWith(Versions.ORDER))
    }

    fun `test tells pre-releases from releases`() {
        for (version in listOf("1.0", "33.0.0-jre", "2.0.21-1.0.28", "5.0.0.Final", "3.2.1.RELEASE", "1.0-android", "2.3.4-native-mt")) {
            assertTrue(version, Versions.isStable(version))
        }
        for (version in listOf("1.0-alpha01", "1.0.0-RC.2", "2.0-M3", "1.0b2", "1.0-SNAPSHOT", "2.1.0-dev-123", "1.0-eap", "4.0.0-milestone-1")) {
            assertFalse(version, Versions.isStable(version))
        }
    }

    fun `test offers the newest stable version from a stable one`() {
        assertEquals(Versions.Offer("1.10.0", null), offer("1.9.0", "1.8.0", "1.9.0", "1.10.0", "2.0.0-alpha01", "2.0.0-SNAPSHOT"))
        assertNull(offer("1.10.0", "1.9.0", "1.10.0", "2.0.0-beta01"))
    }

    fun `test offers pre-releases when asked or when already on one`() {
        assertEquals(Versions.Offer(null, "2.0.0-beta01"), offer("1.10.0", "1.10.0", "2.0.0-beta01", preReleases = true))
        assertEquals(Versions.Offer("2.0.0", "2.1.0-alpha01"), offer("2.0.0-beta01", "2.0.0-rc01", "2.0.0", "2.1.0-alpha01"))
        assertEquals("a pre-release older than the release is no use", Versions.Offer("2.0.0", null), offer("2.0.0-beta01", "2.0.0-rc01", "2.0.0"))
    }

    fun `test a shared version must exist for every library`() {
        val offer = Versions.offer("1.0", listOf(setOf("1.0", "1.1", "1.2"), setOf("1.0", "1.1")), false)
        assertEquals("1.1", offer?.best)
    }

    fun `test keeps to the same flavour`() {
        assertEquals("33.1.0-jre", offer("33.0.0-jre", "33.0.0-jre", "33.1.0-jre", "33.2.0-android")?.best)
    }

    fun `test ignores ancient versions named after a date`() {
        assertNull(offer("2.11.0", "2.11.0", "20030203.000550"))
        assertEquals("20250107", offer("20240303", "20240303", "20250107")?.best)
    }

    fun `test offers nothing for ranges and dynamic versions`() {
        for (version in listOf("1.+", "[1.0,2.0[", "latest.release")) assertNull(version, offer(version, "3.0"))
    }

    private fun offer(current: String, vararg available: String, preReleases: Boolean = false) =
        Versions.offer(current, listOf(available.toSet()), preReleases)

    fun `test the number after a flavour is part of it`() {
        assertEquals("12.8.1.jre8", offer("12.4.2.jre8", "12.4.2.jre8", "12.8.1.jre8", "12.4.2.jre11", "12.8.1.jre11")?.best)
        assertEquals("0.3.1-kotlin-1.9", offer("0.3.0-kotlin-1.9", "0.3.1-kotlin-1.9", "0.3.1-kotlin-2.1", "0.3.0-kotlin-2.1")?.best)
        assertNull(offer("42.2.5", "42.2.5", "42.2.6.jre7"))
    }

    fun `test a version made for another version stays with it`() {
        val ksp = arrayOf("2.1.0-1.0.28", "2.1.0-1.0.29", "2.1.20-1.0.32", "2.2.0-2.0.2", "2.3.0")
        assertEquals("2.1.0-1.0.29", offer("2.1.0-1.0.28", *ksp)?.best)
        assertNull(offer("2.1.0-1.0.29", *ksp))
        assertNull("the second half may be the other project's version", offer("0.3.0-2.1.0", "0.3.0-2.2.0"))
        assertNull(offer("2.1.0-RC-1.0.28", "2.1.0-RC2-1.0.29", "2.1.0-1.0.29"))
        assertNull(offer("1.0", "1.0-1", "2.0-1", "2.0.0-20250101.123456-1"))
    }

    fun `test knows which version another one was made for`() {
        assertTrue(Versions.isPinnedTo("2.1.0-1.0.28", "2.1.0"))
        assertFalse(Versions.isPinnedTo("2.1.0-1.0.28", "2.1"))
        assertFalse(Versions.isPinnedTo("2.1.0-RC1", "2.1.0"))
        assertFalse(Versions.isPinnedTo("2.1.0", "2.1.0"))
    }

    fun `test unknown words are no upgrade`() {
        for (version in listOf("2.0.0-next.1", "2.0.0-pr.1", "2.0.0-SNAP3", "2.0.0-build.1", "2.0.0-insiders", "2.0.0-test")) {
            assertNull(version, offer("1.0.0", version))
        }
    }

    fun `test another numbering scheme is no upgrade`() {
        assertNull(offer("3.0", "2024.09.00"))
        assertNull(offer("2024.1", "20030203.1"))
        assertNull(offer("1.0", "99999999.0", "999999.0"))
        assertEquals("2025.01.00", offer("2024.09.00", "2025.01.00")?.best)
    }

    fun `test text that could break out of the catalogue is no version`() {
        for (version in listOf("9.9.9\"\nx = \"1", "9.9'", "9.9 ", "9.9\n", "9.9/..", "\uFF19.0")) assertNull(version, offer("1.0", version))
    }
}
