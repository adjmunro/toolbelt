package dev.toolbelt.catalogs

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
}
