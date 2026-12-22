package org.gameguard.android.filter

import java.net.IDN
import java.util.Locale

/**
 * Matches hostnames against a locally stored set of blocked ad domains.
 *
 * A rule for "ads.example.com" matches that host and its subdomains, but
 * does not match lookalike domains such as "notads.example.com".
 */
class AdDomainFilter(blockedDomains: Set<String>) {
    private val rules: Set<String> = blockedDomains
        .mapNotNull(::normalizeHost)
        .toSet()

    fun shouldBlock(hostname: String): Boolean {
        val host = normalizeHost(hostname) ?: return false
        return rules.any { rule -> host == rule || host.endsWith(".$rule") }
    }

    fun ruleCount(): Int = rules.size

    private companion object {
        fun normalizeHost(value: String): String? {
            val trimmed = value.trim().removeSuffix(".")
            if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it == '/' || it == ':' }) {
                return null
            }
            return try {
                IDN.toASCII(trimmed).lowercase(Locale.ROOT).takeIf {
                    it.isNotEmpty() && it.split('.').all(String::isNotEmpty)
                }
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
