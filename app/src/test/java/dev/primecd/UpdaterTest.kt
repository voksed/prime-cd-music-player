package dev.primecd

import dev.primecd.update.Updater.Companion.compareVersions
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    @Test
    fun versionsCompareNumerically() {
        assertTrue(compareVersions("0.4.1", "0.4.0") > 0)
        assertTrue(compareVersions("0.10.0", "0.9.9") > 0)
        assertTrue(compareVersions("1.0", "0.99.99") > 0)
        assertTrue(compareVersions("0.4.0", "0.4.0") == 0)
        assertTrue(compareVersions("0.4", "0.4.0") == 0)
        assertTrue(compareVersions("0.3.9", "0.4.0") < 0)
        assertTrue(compareVersions("0.4.0-beta", "0.4.0") == 0)
    }
}
