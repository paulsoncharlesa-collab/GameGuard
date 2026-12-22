package org.gameguard.android.filter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdDomainFilterTest {
    private val filter = AdDomainFilter(
        setOf("ads.example.com", "tracker.example.net", "ADS.EXAMPLE.ORG.")
    )

    @Test
    fun blocksExactDomain() {
        assertTrue(filter.shouldBlock("ads.example.com"))
    }

    @Test
    fun blocksSubdomains() {
        assertTrue(filter.shouldBlock("video.ads.example.com"))
    }

    @Test
    fun doesNotBlockLookalikeDomains() {
        assertFalse(filter.shouldBlock("notads.example.com"))
        assertFalse(filter.shouldBlock("ads.example.com.attacker.test"))
    }

    @Test
    fun matchingIsCaseInsensitiveAndIgnoresTrailingDot() {
        assertTrue(filter.shouldBlock("ADS.EXAMPLE.ORG."))
    }

    @Test
    fun invalidOrEmptyHostsAreNotBlocked() {
        assertFalse(filter.shouldBlock(""))
        assertFalse(filter.shouldBlock("   "))
        assertFalse(filter.shouldBlock("ads.example.com/path"))
    }

    @Test
    fun reportsNumberOfUniqueNormalizedRules() {
        assertEquals(3, filter.ruleCount())
    }
}
