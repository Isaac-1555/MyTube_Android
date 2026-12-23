package com.example.mytube.browser

import com.example.mytube.util.Constants
import java.net.URI
import java.net.URLDecoder

enum class NavigationDecision { ALLOW, BLOCK }

/**
 * Top-level navigation gate shared by every tab.
 *
 * The rule: a tab can always move around its own site, and a link the user
 * actually clicked may leave the site and open in the same WebView so the
 * website is visible in the app. Anything that tries to leave the site without
 * a gesture - automatic redirects, JS navigations, popup attempts - is stopped,
 * as are ad/tracker destinations and non-web schemes.
 *
 * YouTube wraps outside links as youtube.com/redirect?q=<target>. That
 * redirector is only followed after a clicked navigation, and only to the
 * target it carried.
 *
 * Deliberately free of Android types so it is unit-testable on the JVM.
 */
object NavigationPolicy {
    /** How long a clicked navigation may keep following server redirects. */
    const val CLICK_REDIRECT_WINDOW_MS = 10_000L

    private val youtubeHosts = setOf(
        Constants.YOUTUBE_HOST,
        Constants.YOUTUBE_WWW_HOST,
        Constants.YOUTUBE_M_HOST,
        Constants.YOUTUBE_SHORT,
        "music.youtube.com",
    )

    private val authHosts = setOf(
        "accounts.google.com",
        "accounts.youtube.com",
    )

    fun hostOf(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val host = runCatching { URI(url).host }.getOrNull() ?: return null
        return host.lowercase()
    }

    fun isWebUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        return !uri.host.isNullOrBlank()
    }

    fun isYoutubeHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val h = host.lowercase()
        return youtubeHosts.any { h == it || h.endsWith(".$it") }
    }

    fun isSameSite(host: String?, pageHost: String?): Boolean {
        if (host.isNullOrBlank() || pageHost.isNullOrBlank()) return false
        val h = host.lowercase()
        val p = pageHost.lowercase()
        return h == p || h.endsWith(".$p") || p.endsWith(".$h")
    }

    /**
     * The real destination carried by a YouTube `/redirect?q=...` link, or null
     * when [url] is not such a redirector (or its target is not a web URL).
     */
    fun youtubeRedirectTarget(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (!isYoutubeHost(uri.host)) return null
        if (uri.path != "/redirect") return null
        val target = queryParam(uri.rawQuery, "q")?.trim().orEmpty()
        return target.takeIf { isWebUrl(it) }
    }

    fun matchesRedirectTarget(requestUrl: String?, targetUrl: String?): Boolean {
        val requestHost = hostOf(requestUrl) ?: return false
        val targetHost = hostOf(targetUrl) ?: return false
        return isWebUrl(requestUrl) && requestHost == targetHost
    }

    /** True when navigating to [url] is just moving around the current site. */
    fun isInternalTarget(url: String?, currentPageUrl: String?, youtubeFamily: Boolean): Boolean {
        val host = hostOf(url) ?: return false
        if (host in authHosts) return true
        if (youtubeFamily && isYoutubeHost(host)) return true
        return isSameSite(host, hostOf(currentPageUrl))
    }

    fun decide(
        requestUrl: String?,
        currentPageUrl: String?,
        youtubeFamily: Boolean,
        hasGesture: Boolean,
        isRedirect: Boolean,
        clickRedirectActive: Boolean,
        clickedRedirectTargetMatches: Boolean = false,
        blockedByFilter: Boolean,
    ): NavigationDecision {
        if (!isWebUrl(requestUrl)) return NavigationDecision.BLOCK
        val redirector = youtubeRedirectTarget(requestUrl) != null
        // A redirector to a filtered ad/tracker destination is blocked even
        // though the redirector itself sits on a YouTube host.
        if (redirector && blockedByFilter) return NavigationDecision.BLOCK
        if (isInternalTarget(requestUrl, currentPageUrl, youtubeFamily)) {
            return NavigationDecision.ALLOW
        }
        if (blockedByFilter) return NavigationDecision.BLOCK
        if (hasGesture) return NavigationDecision.ALLOW
        if (isRedirect && clickRedirectActive) return NavigationDecision.ALLOW
        if (clickedRedirectTargetMatches) return NavigationDecision.ALLOW
        return NavigationDecision.BLOCK
    }

    private fun queryParam(rawQuery: String?, name: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        for (part in rawQuery.split('&')) {
            val eq = part.indexOf('=')
            val rawKey = if (eq >= 0) part.substring(0, eq) else part
            val key = runCatching { URLDecoder.decode(rawKey, "UTF-8") }.getOrNull() ?: continue
            if (key != name) continue
            val rawValue = if (eq >= 0) part.substring(eq + 1) else ""
            return runCatching { URLDecoder.decode(rawValue, "UTF-8") }.getOrNull()
        }
        return null
    }
}
