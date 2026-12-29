package com.blockbuddy.service

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Fast, low-allocation URL bar extractor supporting all major Android browsers.
 *
 * Uses direct View ID lookups first (O(1) via AccessibilityNodeInfo.findAccessibilityNodeInfosByViewId)
 * and falls back to shallow EditText inspection only if a browser changes its view ID.
 */
object BrowserUrlExtractor {

    private val BROWSER_URL_BAR_IDS: Map<String, List<String>> = mapOf(
        // Chrome family
        "com.android.chrome" to listOf("com.android.chrome:id/url_bar"),
        "com.chrome.beta" to listOf("com.chrome.beta:id/url_bar"),
        "com.chrome.dev" to listOf("com.chrome.dev:id/url_bar"),
        "com.chrome.canary" to listOf("com.chrome.canary:id/url_bar"),
        // Brave family
        "com.brave.browser" to listOf("com.brave.browser:id/url_bar"),
        "com.brave.browser_beta" to listOf("com.brave.browser_beta:id/url_bar"),
        "com.brave.browser_nightly" to listOf("com.brave.browser_nightly:id/url_bar"),
        // Firefox family
        "org.mozilla.firefox" to listOf(
            "org.mozilla.firefox:id/mozac_browser_toolbar_url_view",
            "org.mozilla.firefox:id/url_bar_title"
        ),
        "org.mozilla.firefox_beta" to listOf("org.mozilla.firefox_beta:id/mozac_browser_toolbar_url_view"),
        "org.mozilla.fenix" to listOf("org.mozilla.fenix:id/mozac_browser_toolbar_url_view"),
        "org.mozilla.focus" to listOf("org.mozilla.focus:id/mozac_browser_toolbar_url_view"),
        "io.github.forkmaintainers.iceraven" to listOf("io.github.forkmaintainers.iceraven:id/mozac_browser_toolbar_url_view"),
        "us.spotco.fennec_dos" to listOf("us.spotco.fennec_dos:id/mozac_browser_toolbar_url_view"),
        // Edge
        "com.microsoft.emmx" to listOf("com.microsoft.emmx:id/url_bar"),
        "com.microsoft.emmx.beta" to listOf("com.microsoft.emmx.beta:id/url_bar"),
        // Samsung Internet
        "com.sec.android.app.sbrowser" to listOf("com.sec.android.app.sbrowser:id/location_bar_edit_text"),
        "com.sec.android.app.sbrowser.beta" to listOf("com.sec.android.app.sbrowser.beta:id/location_bar_edit_text"),
        // Opera family
        "com.opera.browser" to listOf("com.opera.browser:id/url_field"),
        "com.opera.mini.native" to listOf("com.opera.mini.native:id/url_field"),
        "com.opera.gx" to listOf("com.opera.gx:id/url_field"),
        "com.opera.touch" to listOf("com.opera.touch:id/addressbarEdit"),
        // Vivaldi
        "com.vivaldi.browser" to listOf("com.vivaldi.browser:id/url_bar"),
        // DuckDuckGo
        "com.duckduckgo.mobile.android" to listOf("com.duckduckgo.mobile.android:id/omnibarTextInput"),
        // Kiwi / Chromium forks / Privacy browsers
        "com.kiwibrowser.browser" to listOf("com.kiwibrowser.browser:id/url_bar"),
        "org.cromite.cromite" to listOf("org.cromite.cromite:id/url_bar"),
        "mark.via.gp" to listOf("mark.via.gp:id/aw"),
        "com.yandex.browser" to listOf("com.yandex.browser:id/bro_omnibar_address_title_text"),
        "com.UCMobile.intl" to listOf("com.UCMobile.intl:id/url"),
        "com.mi.globalbrowser" to listOf("com.mi.globalbrowser:id/url"),
        "com.huawei.browser" to listOf("com.huawei.browser:id/url_bar"),
        "org.torproject.torbrowser" to listOf("org.torproject.torbrowser:id/mozac_browser_toolbar_url_view"),
        "com.ecosia.android" to listOf("com.ecosia.android:id/url_bar"),
        "com.qwant.liberty" to listOf("com.qwant.liberty:id/mozac_browser_toolbar_url_view")
    )

    val SUPPORTED_BROWSERS: Set<String> = BROWSER_URL_BAR_IDS.keys

    @Volatile
    private var dynamicBrowsers: Set<String> = emptySet()

    /**
     * Discovers ALL installed browser apps (any app handling browsable https:// intents)
     * so even a newly impulse-installed obscure browser is automatically protected.
     */
    fun refreshInstalledBrowsers(context: Context) {
        try {
            val pm = context.packageManager
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
            }
            val resolved = pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            val discovered = HashSet<String>(resolved.size)
            for (info in resolved) {
                val pkg = info.activityInfo?.packageName ?: continue
                if (pkg == context.packageName || pkg == "android" || pkg == "com.android.settings") continue
                discovered.add(pkg)
            }
            dynamicBrowsers = discovered
        } catch (_: Exception) {
        }
    }

    fun isBrowserPackage(packageName: String): Boolean {
        return BROWSER_URL_BAR_IDS.containsKey(packageName) ||
            dynamicBrowsers.contains(packageName) ||
            packageName.contains("browser") ||
            packageName.contains("chrome") ||
            packageName.contains("firefox")
    }

    fun extractUrl(root: AccessibilityNodeInfo?, packageName: String): String? {
        if (root == null) return null

        // 1. Fast path: exact View ID lookup
        val knownIds = BROWSER_URL_BAR_IDS[packageName]
        if (knownIds != null) {
            for (viewId in knownIds) {
                val nodes = try {
                    root.findAccessibilityNodeInfosByViewId(viewId)
                } catch (_: Exception) {
                    null
                }
                if (!nodes.isNullOrEmpty()) {
                    for (node in nodes) {
                        val candidate = node.text?.toString()?.trim()
                        if (!candidate.isNullOrEmpty() && looksLikeUrlOrDomain(candidate)) {
                            return candidate
                        }
                    }
                }
            }
        }

        // 2. Fallback: shallow BFS (max 25 nodes) looking for a URL-like EditText/TextView
        return findUrlShallow(root, maxNodes = 25)
    }

    private fun findUrlShallow(root: AccessibilityNodeInfo, maxNodes: Int): String? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0

        while (queue.isNotEmpty() && visited < maxNodes) {
            val node = queue.removeFirst()
            visited++

            val cls = node.className?.toString().orEmpty()
            if (cls.endsWith("EditText") || node.viewIdResourceName?.contains("url") == true ||
                node.viewIdResourceName?.contains("address") == true ||
                node.viewIdResourceName?.contains("omnibar") == true
            ) {
                val text = node.text?.toString()?.trim()
                if (!text.isNullOrEmpty() && looksLikeUrlOrDomain(text)) {
                    return text
                }
            }

            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                queue.add(child)
            }
        }
        return null
    }

    private fun looksLikeUrlOrDomain(text: String): Boolean {
        if (text.length < 4 || text.length > 2048) return false
        if (text.startsWith("http://") || text.startsWith("https://")) return true
        // Must contain a dot without spaces before the first slash (e.g. "x.com/home")
        val firstSlash = text.indexOf('/')
        val hostPart = if (firstSlash >= 0) text.substring(0, firstSlash) else text
        return hostPart.contains('.') && !hostPart.contains(' ')
    }
}
