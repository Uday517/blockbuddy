package com.blockbuddy.data

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.net.URLDecoder
import java.util.Locale

/**
 * Permanent, non-disableable, non-unlockable 18+ / Adult content matcher.
 *
 * Defense layers:
 * 1. O(1) HashSet suffix matching across curated global & regional adult domains.
 * 2. Adult-only TLDs (.xxx, .porn, .sex, .adult, .webcam, .cam).
 * 3. Percent-decoding + zero-width char stripping so obfuscated URLs (%70%6f%72%6e) cannot bypass.
 * 4. Explicit NSFW path, subreddit, and search-query heuristics.
 */
class AdultBlocklist(
    private val domains: Set<String> = DEFAULT_FALLBACK_DOMAINS
) {

    fun isAdultDomain(rawDomain: String): Boolean {
        val host = extractHost(safeDecode(rawDomain))
        if (host.isEmpty()) return false

        for (tld in ADULT_TLDS) {
            if (host.endsWith(tld)) return true
        }

        if (matchesDomainSet(host, domains)) return true

        for (token in ADULT_DOMAIN_TOKENS) {
            if (host.contains(token)) return true
        }

        return false
    }

    fun isAdultUrl(rawUrl: String): Boolean {
        val decoded = safeDecode(rawUrl).trim().lowercase(Locale.ROOT)
        if (decoded.isEmpty()) return false

        val host = extractHost(decoded)
        if (isAdultDomain(host)) return true

        for (pattern in ADULT_URL_PATTERNS) {
            if (decoded.contains(pattern)) return true
        }

        if (isSearchQueryUrl(decoded)) {
            val normalizedQuery = decoded.replace("+", " ").replace("-", " ")
            for (term in ADULT_SEARCH_TERMS) {
                if (containsWholeWord(normalizedQuery, term)) return true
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

    private fun safeDecode(input: String): String {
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
