package tn.loukious.facebookappadsremover.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FacebookVersionsTest {
    @Test fun exactTestedVersionsAreMarkedTested() {
        for (version in listOf("591.1.0.61.56", "587.0.0.39.55", "580.0.0.51.74", "576.0.0.42.73")) {
            val result = FacebookVersions.classify(version, 1L)
            assertEquals(version, FacebookVersionStatus.TESTED, result.status)
        }
    }

    @Test fun testedMajorTrainsMatchAnyBuildInThatTrain() {
        assertEquals(FacebookVersionStatus.TESTED, FacebookVersions.classify("588.0.0.7.55").status)
        assertEquals(FacebookVersionStatus.TESTED, FacebookVersions.classify("589.0.0.21.98").status)
    }

    @Test fun intermediateVersionsWithinRangeAreSupported() {
        for (version in listOf("591.0.0.10.50", "585.0.0.40.10", "578.0.0.1.2", "576.1.0.0.1")) {
            val result = FacebookVersions.classify(version)
            assertEquals(version, FacebookVersionStatus.SUPPORTED, result.status)
        }
    }

    @Test fun versionsAboveLatestTestedAreFlaggedNewer() {
        val result = FacebookVersions.classify("592.0.0.1.1")
        assertEquals(FacebookVersionStatus.NEWER, result.status)
        assertEquals(592, result.major)
    }

    @Test fun versionsBelowMinimumAreUnsupported() {
        for (version in listOf("575.0.0.1.1", "571.0.0.44.73", "566.0.0.48.73")) {
            val result = FacebookVersions.classify(version)
            assertEquals(version, FacebookVersionStatus.UNSUPPORTED, result.status)
        }
    }

    @Test fun invalidOrMissingVersionNamesReturnUnknown() {
        for (version in listOf(null, "", "   ", "dev-build", "0.1.0")) {
            val result = FacebookVersions.classify(version)
            assertEquals(FacebookVersionStatus.UNKNOWN, result.status)
            assertNull(result.major)
        }
    }
}
