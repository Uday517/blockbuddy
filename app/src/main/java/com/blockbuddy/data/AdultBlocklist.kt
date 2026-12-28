package com.blockbuddy.data

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Locale

/**
 * Permanent, non-disableable, non-unlockable 18+ / Adult content matcher.
 *
 * Uses O(1) HashSet suffix matching, adult TLD checks, and targeted URL/search-query heuristics
 * so hot-path checks take microseconds and zero allocations beyond domain normalization.
 */
class AdultBlocklist(
    private val domains: Set<String> = DEFAULT_FALLBACK_DOMAINS
) {

    fun isAdultDomain(rawDomain: String): Boolean {
        val host = extractHost(rawDomain)
        if (host.isEmpty()) return false

        // 1. Adult-only TLDs
        for (tld in ADULT_TLDS) {
            if (host.endsWith(tld)) return true
        }

        // 2. Exact match or parent domain suffix match (blocks www., m., cdn., etc.)
        if (matchesDomainSet(host, domains)) return true

        // 3. Unambiguous adult domain tokens
        for (token in ADULT_DOMAIN_TOKENS) {
            if (host.contains(token)) return true
        }

        return false
    }

    fun isAdultUrl(rawUrl: String): Boolean {
        val cleaned = rawUrl.trim().lowercase(Locale.ROOT)
        if (cleaned.isEmpty()) return false

        val host = extractHost(cleaned)
        if (isAdultDomain(host)) return true

        // Check explicit NSFW paths / subreddits / search queries
        for (pattern in ADULT_URL_PATTERNS) {
            if (cleaned.contains(pattern)) return true
        }

        // Check search queries on common search engines
        if (isSearchQueryUrl(cleaned)) {
            val decoded = cleaned.replace("+", " ").replace("%20", " ")
            for (term in ADULT_SEARCH_TERMS) {
                if (containsWholeWord(decoded, term)) return true
            }
        }

        return false
    }

    fun isAdultApp(packageName: String): Boolean {
        val pkg = packageName.trim().lowercase(Locale.ROOT)
        if (pkg.isEmpty()) return false
        for (token in ADULT_APP_PACKAGE_TOKENS) {
            if (pkg.contains(token)) return true
        }
        return false
    }

    private fun isSearchQueryUrl(url: String): Boolean {
        return url.contains("q=") || url.contains("query=") || url.contains("p=") || url.contains("/search")
    }

    private fun containsWholeWord(text: String, word: String): Boolean {
        var idx = text.indexOf(word)
        while (idx >= 0) {
            val beforeOk = idx == 0 || !text[idx - 1].isLetterOrDigit()
            val end = idx + word.length
            val afterOk = end >= text.length || !text[end].isLetterOrDigit()
            if (beforeOk && afterOk) return true
            idx = text.indexOf(word, idx + 1)
        }
        return false
    }

    companion object {
        private val ADULT_TLDS = arrayOf(
            ".xxx", ".porn", ".sex", ".adult", ".webcam", ".cam"
        )

        private val ADULT_DOMAIN_TOKENS = arrayOf(
            "pornhub", "xvideos", "xnxx", "xhamster", "redtube", "youporn",
            "spankbang", "eporner", "hqporner", "brazzers", "nhentai",
            "hentai", "rule34", "chaturbate", "stripchat", "bongacams",
            "camsoda", "myfreecams", "livejasmin", "onlyfans", "fansly",
            "porntube", "porndoe", "porntrex", "pornmd", "pornhat",
            "sexvideo", "sextube", "livecams", "camwhores", "fapello",
            "redgifs", "erome", "missav", "javhd", "javguru", "hanime",
            "motherless", "xozilla", "youjizz", "keezmovies", "extremetube",
            "mrdeepfakes", "theporndude"
        )

        private val ADULT_URL_PATTERNS = arrayOf(
            "/r/nsfw", "/r/porn", "/r/gonewild", "/r/hentai", "/r/rule34",
            "/r/realgirls", "/r/nsfw_gif", "/r/nudes", "/r/boobs", "/r/ass",
            "/r/milf", "/r/pawg", "/r/ecchi", "/r/lewd", "/r/onlyfans",
            "/porn/", "/hentai/", "/xxx/", "/nsfw/", "/camgirls/"
        )

        private val ADULT_SEARCH_TERMS = arrayOf(
            "porn", "porno", "pornhub", "xvideos", "xnxx", "xhamster",
            "hentai", "rule34", "nsfw", "xxx", "nude", "nudes", "blowjob",
            "handjob", "milf", "bdsm", "camgirl", "onlyfans leak", "sex video",
            "jav", "redtube", "youporn", "spankbang", "chaturbate", "stripchat"
        )

        private val ADULT_APP_PACKAGE_TOKENS = arrayOf(
            "pornhub", "xvideos", "xnxx", "xhamster", "hentai", "chaturbate",
            "stripchat", "onlyfans", "bongacams", "redtube", "youporn", "xxx"
        )

        private val DEFAULT_FALLBACK_DOMAINS = setOf(
            "pornhub.com", "xvideos.com", "xnxx.com", "xhamster.com",
            "redtube.com", "youporn.com", "spankbang.com", "eporner.com",
            "onlyfans.com", "chaturbate.com", "stripchat.com", "nhentai.net",
            "rule34.xxx", "hanime.tv", "brazzers.com", "redgifs.com"
        )

        fun loadFromStream(stream: InputStream): AdultBlocklist {
            val set = HashSet<String>(512)
            BufferedReader(InputStreamReader(stream)).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    val trimmed = line.trim().lowercase(Locale.ROOT)
                    if (trimmed.isNotEmpty() && !trimmed.startsWith("#")) {
                        set.add(trimmed.removePrefix("www."))
                    }
                    line = reader.readLine()
                }
            }
            set.addAll(DEFAULT_FALLBACK_DOMAINS)
            return AdultBlocklist(set)
        }

        /**
         * Extracts normalized lowercase host from a URL, domain, or address-bar string.
         */
        fun extractHost(rawInput: String): String {
            var s = rawInput.trim().lowercase(Locale.ROOT)
            if (s.isEmpty()) return ""

            // Strip scheme if present
            val schemeIdx = s.indexOf("://")
            if (schemeIdx >= 0) {
                s = s.substring(schemeIdx + 3)
            }

            // Strip userinfo@
            val atIdx = s.indexOf('@')
            val slashIdx = s.indexOf('/')
            if (atIdx >= 0 && (slashIdx < 0 || atIdx < slashIdx)) {
                s = s.substring(atIdx + 1)
            }

            // Strip path, query, fragment, whitespace
            val endIdx = s.indexOfAny(charArrayOf('/', '?', '#', ' ', '\n', '\t'))
            if (endIdx >= 0) {
                s = s.substring(0, endIdx)
            }

            // Strip port
            val colonIdx = s.indexOf(':')
            if (colonIdx >= 0) {
                s = s.substring(0, colonIdx)
            }

            // Trim trailing dot (FQDN from DNS)
            s = s.trimEnd('.')
            return s
        }

        /**
         * Returns true if [host] equals any domain in [domainSet] or is a subdomain of one.
         * Example: "mobile.x.com" matches "x.com" in O(number of dots).
         */
        fun matchesDomainSet(host: String, domainSet: Set<String>): Boolean {
            if (host.isEmpty() || domainSet.isEmpty()) return false
            var current = host
            while (true) {
                if (domainSet.contains(current)) return true
                val dot = current.indexOf('.')
                if (dot < 0 || dot == current.length - 1) return false
                current = current.substring(dot + 1)
            }
        }
    }
}
