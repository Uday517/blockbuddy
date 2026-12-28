package com.blockbuddy.data

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.net.URLDecoder
import java.util.Locale

/**
 * Ultra-fast permanent, non-disableable, non-unlockable 18+ / Adult content matcher.
 *
 * Hot-path performance:
 * - Exact & parent-subdomain lookup via O(labels) HashSet probe.
 * - Single-pass O(n) Aho-Corasick automaton for all adult domain tokens & URL patterns
 *   (zero per-call heap allocations on clean ASCII domains).
 * - Fast-path skip of URL decoding & zero-width stripping unless '%' or '\u200B' is present.
 */
class AdultBlocklist(
    private val domains: Set<String> = DEFAULT_FALLBACK_DOMAINS
) {

    fun isAdultDomain(rawDomain: String): Boolean {
        val host = extractHost(fastClean(rawDomain))
        if (host.isEmpty()) return false

        // 1. Fast suffix check for adult-only TLDs
        val lastDot = host.lastIndexOf('.')
        if (lastDot >= 0 && ADULT_TLDS.contains(host.substring(lastDot))) {
            return true
        }

        // 2. O(labels) HashSet exact + parent subdomain match
        if (matchesDomainSet(host, domains)) return true

        // 3. Single-pass O(n) Aho-Corasick token scan (replaces 56 linear contains() loops!)
        return DOMAIN_TOKEN_AUTOMATON.containsAny(host)
    }

    fun isAdultUrl(rawUrl: String): Boolean {
        val cleaned = fastClean(rawUrl).trim().lowercase(Locale.ROOT)
        if (cleaned.isEmpty()) return false

        val host = extractHost(cleaned)
        if (isAdultDomain(host)) return true

        // Fast single-pass check for explicit NSFW paths/subreddits
        if (cleaned.indexOf('/') >= 0 && URL_PATTERN_AUTOMATON.containsAny(cleaned)) {
            return true
        }

        // Search-query inspection only when URL looks like a search query
        if (isSearchQueryUrl(cleaned)) {
            val normalizedQuery = cleaned.replace('+', ' ').replace('-', ' ')
            for (term in ADULT_SEARCH_TERMS) {
                if (containsWholeWord(normalizedQuery, term)) return true
            }
        }

        return false
    }

    fun isAdultApp(packageName: String): Boolean {
        if (packageName.isEmpty()) return false
        return APP_PACKAGE_AUTOMATON.containsAny(packageName.lowercase(Locale.ROOT))
    }

    /**
     * Zero-allocation fast path when input has no '%' or zero-width chars (99.9% of DNS queries).
     */
    private fun fastClean(input: String): String {
        var hasSpecial = false
        for (i in input.indices) {
            val ch = input[i]
            if (ch == '%' || ch == '\u200B' || ch == '\u200C' || ch == '\u200D') {
                hasSpecial = true
                break
            }
        }
        if (!hasSpecial) return input

        val stripped = input.replace("\u200B", "").replace("\u200C", "").replace("\u200D", "")
        if (!stripped.contains('%')) return stripped
        return try {
            URLDecoder.decode(stripped, "UTF-8")
        } catch (_: Exception) {
            stripped
        }
    }

    private fun isSearchQueryUrl(url: String): Boolean {
        return url.contains("q=") || url.contains("query=") || url.contains("p=") ||
            url.contains("search_query=") || url.contains("/search")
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
        private val ADULT_TLDS = hashSetOf(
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
            "mrdeepfakes", "theporndude", "desiporn", "desisex", "indianporn",
            "malluporn", "masalaseen", "bhabhiporn", "antarvasna", "fsiblog",
            "kamababa", "xmaster", "xvids", "pornvideos", "freeadult"
        )

        private val ADULT_URL_PATTERNS = arrayOf(
            "/r/nsfw", "/r/porn", "/r/gonewild", "/r/hentai", "/r/rule34",
            "/r/realgirls", "/r/nsfw_gif", "/r/nudes", "/r/boobs", "/r/ass",
            "/r/milf", "/r/pawg", "/r/ecchi", "/r/lewd", "/r/onlyfans",
            "/r/indianbabes", "/r/desigonewild", "/r/cumsluts", "/r/thick",
            "/porn/", "/hentai/", "/xxx/", "/nsfw/", "/camgirls/", "/erotica/"
        )

        private val ADULT_SEARCH_TERMS = arrayOf(
            "porn", "porno", "pornhub", "xvideos", "xnxx", "xhamster",
            "hentai", "rule34", "nsfw", "xxx", "nude", "nudes", "blowjob",
            "handjob", "milf", "bdsm", "camgirl", "onlyfans leak", "sex video",
            "sex videos", "desi sex", "indian porn", "jav", "redtube",
            "youporn", "spankbang", "chaturbate", "stripchat", "erome", "fapello"
        )

        private val ADULT_APP_PACKAGE_TOKENS = arrayOf(
            "pornhub", "xvideos", "xnxx", "xhamster", "hentai", "chaturbate",
            "stripchat", "onlyfans", "bongacams", "redtube", "youporn", "xxx"
        )

        private val DOMAIN_TOKEN_AUTOMATON = AhoCorasickMatcher(ADULT_DOMAIN_TOKENS)
        private val URL_PATTERN_AUTOMATON = AhoCorasickMatcher(ADULT_URL_PATTERNS)
        private val APP_PACKAGE_AUTOMATON = AhoCorasickMatcher(ADULT_APP_PACKAGE_TOKENS)

        private val DEFAULT_FALLBACK_DOMAINS = setOf(
            "pornhub.com", "xvideos.com", "xnxx.com", "xhamster.com",
            "redtube.com", "youporn.com", "spankbang.com", "eporner.com",
            "onlyfans.com", "chaturbate.com", "stripchat.com", "nhentai.net",
            "rule34.xxx", "hanime.tv", "brazzers.com", "redgifs.com"
        )

        fun loadFromStream(stream: InputStream): AdultBlocklist {
            val set = HashSet<String>(768)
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

        fun extractHost(rawInput: String): String {
            var s = rawInput.trim().lowercase(Locale.ROOT)
            if (s.isEmpty()) return ""

            val schemeIdx = s.indexOf("://")
            if (schemeIdx >= 0) {
                s = s.substring(schemeIdx + 3)
            }

            val atIdx = s.indexOf('@')
            val slashIdx = s.indexOf('/')
            if (atIdx >= 0 && (slashIdx < 0 || atIdx < slashIdx)) {
                s = s.substring(atIdx + 1)
            }

            val endIdx = s.indexOfAny(charArrayOf('/', '?', '#', ' ', '\n', '\t'))
            if (endIdx >= 0) {
                s = s.substring(0, endIdx)
            }

            val colonIdx = s.indexOf(':')
            if (colonIdx >= 0) {
                s = s.substring(0, colonIdx)
            }

            return s.trimEnd('.')
        }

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
