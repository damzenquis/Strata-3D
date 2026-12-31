package app.strata3d.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
    private val releases = "https://github.com/damzenquis/Strata-3D/releases"

    @Test fun versionFromTheReleasesAddress() {
        assertEquals("0.10.1", Updates.versionOf("$releases/tag/v0.10.1"))
        assertEquals("1.0", Updates.versionOf("$releases/tag/v1.0"))
        // No release, a test tag, a public Wi-Fi's sign-in page, no answer.
        assertNull(Updates.versionOf(releases))
        assertNull(Updates.versionOf("$releases/tag/v0.3.0-test1"))
        assertNull(Updates.versionOf("http://wifi.example/login?to=/releases/tag/v9.9"))
        assertNull(Updates.versionOf(null))
    }

    @Test fun aMissingReleaseIsNotAMissingConnection() {
        assertTrue(Updates.hasNoRelease(404, null))
        assertTrue(Updates.hasNoRelease(302, releases))
        assertFalse(Updates.hasNoRelease(302, "http://wifi.example/login"))
        assertFalse(Updates.hasNoRelease(503, null))
    }

    @Test fun newerIsByNumberNotByText() {
        assertTrue(Updates.isNewer("0.10.2", "0.10.1"))
        assertTrue(Updates.isNewer("0.10.0", "0.9.9"))
        assertTrue(Updates.isNewer("1.0", "0.10.1"))
        assertTrue(Updates.isNewer("0.10.1", "0.10"))
        assertFalse(Updates.isNewer("0.10.0", "0.10.0"))
        assertFalse(Updates.isNewer("0.10", "0.10.0"))
        assertFalse(Updates.isNewer("0.2.1", "0.3.0"))
    }
}
