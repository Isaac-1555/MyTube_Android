package com.example.mytube.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationPolicyTest {

    private val youtubeVideo = "https://www.youtube.com/watch?v=abc"
    private val external = "https://example.org/article"

    private fun decide(
        url: String?,
        page: String? = youtubeVideo,
        youtubeFamily: Boolean = true,
        gesture: Boolean = false,
        redirect: Boolean = false,
        redirectActive: Boolean = false,
        clickedTargetMatches: Boolean = false,
        blocked: Boolean = false,
    ) = NavigationPolicy.decide(
        requestUrl = url,
        currentPageUrl = page,
        youtubeFamily = youtubeFamily,
        hasGesture = gesture,
        isRedirect = redirect,
        clickRedirectActive = redirectActive,
        clickedRedirectTargetMatches = clickedTargetMatches,
        blockedByFilter = blocked,
    )

    @Test
    fun `clicked external link opens in the app`() {
        assertEquals(
            NavigationDecision.ALLOW,
            decide(external, gesture = true)
        )
    }

    @Test
    fun `external navigation without a gesture is blocked`() {
        assertEquals(
            NavigationDecision.BLOCK,
            decide(external)
        )
    }

    @Test
    fun `server redirect after a clicked redirector is allowed`() {
        assertEquals(
            NavigationDecision.ALLOW,
            decide(external, redirect = true, redirectActive = true)
        )
    }

    @Test
    fun `redirect without an active clicked chain is blocked`() {
        assertEquals(
            NavigationDecision.BLOCK,
            decide(external, redirect = true, redirectActive = false)
        )
    }

    @Test
    fun `JavaScript navigation is not a redirect and is blocked`() {
        assertEquals(
            NavigationDecision.BLOCK,
            decide(external, gesture = false, redirect = false, redirectActive = true)
        )
    }

    @Test
    fun `ad tracker targets stay blocked even on a click`() {
        assertEquals(
            NavigationDecision.BLOCK,
            decide("https://doubleclick.net/ad", gesture = true, blocked = true)
        )
    }

    @Test
    fun `non-web schemes are blocked`() {
        assertEquals(NavigationDecision.BLOCK, decide("intent://scan", gesture = true))
        assertEquals(NavigationDecision.BLOCK, decide("file:///etc/hosts", gesture = true))
        assertEquals(NavigationDecision.BLOCK, decide("javascript:alert(1)", gesture = true))
    }

    @Test
    fun `same-site navigation is always allowed`() {
        assertEquals(
            NavigationDecision.ALLOW,
            decide("https://www.youtube.com/feed/subscriptions")
        )
        assertEquals(
            NavigationDecision.ALLOW,
            decide("https://m.youtube.com/watch?v=xyz")
        )
    }

    @Test
    fun `account hosts stay allowed`() {
        assertEquals(
            NavigationDecision.ALLOW,
            decide("https://accounts.google.com/signin")
        )
    }

    @Test
    fun `external site's own links keep working after opening it`() {
        assertEquals(
            NavigationDecision.ALLOW,
            decide(
                "https://example.org/next",
                page = external,
                gesture = false
            )
        )
        assertEquals(
            NavigationDecision.ALLOW,
            decide(
                "https://sub.example.org/page",
                page = external,
                gesture = false
            )
        )
    }

    @Test
    fun `external page cannot silently jump to another external site`() {
        assertEquals(
            NavigationDecision.BLOCK,
            decide(
                "https://ads.example.net/pop",
                page = external,
                gesture = false
            )
        )
    }

    @Test
    fun `movies tab allows same-site without gesture but blocks external without gesture`() {
        val page = "https://movies.example/watch"
        assertEquals(
            NavigationDecision.ALLOW,
            decide("https://movies.example/episode", page = page, youtubeFamily = false)
        )
        assertEquals(
            NavigationDecision.BLOCK,
            decide("https://other.example/", page = page, youtubeFamily = false)
        )
        assertEquals(
            NavigationDecision.ALLOW,
            decide("https://other.example/", page = page, youtubeFamily = false, gesture = true)
        )
    }

    @Test
    fun `youtube hosts are not automatically internal on movie tabs`() {
        val page = "https://movies.example/watch"
        assertEquals(
            NavigationDecision.BLOCK,
            decide(
                "https://www.youtube.com/watch?v=abc",
                page = page,
                youtubeFamily = false
            )
        )
    }

    @Test
    fun `clicked youtube redirector opens and its warning page may redirect to the target`() {
        val redirector =
            "https://www.youtube.com/redirect?event=video_description&q=https%3A%2F%2Fexample.org%2Farticle"
        val target = NavigationPolicy.youtubeRedirectTarget(redirector)
        assertEquals(external, target)
        assertEquals(
            NavigationDecision.ALLOW,
            decide(redirector, gesture = true)
        )
        assertEquals(
            NavigationDecision.ALLOW,
            decide(external, page = redirector, clickedTargetMatches = true)
        )
    }

    @Test
    fun `opening the youtube redirector without a click never forwards to its target`() {
        val redirector = "https://www.youtube.com/redirect?q=https%3A%2F%2Fexample.org%2Farticle"
        assertEquals(
            NavigationDecision.ALLOW,
            decide(redirector, gesture = false)
        )
        assertEquals(
            NavigationDecision.BLOCK,
            decide(external, page = redirector, gesture = false, clickedTargetMatches = false)
        )
    }

    @Test
    fun `clicked redirector to an ad tracker target is blocked`() {
        val redirector = "https://www.youtube.com/redirect?q=https%3A%2F%2Fdoubleclick.net%2Fad"
        assertEquals(
            NavigationDecision.BLOCK,
            decide(redirector, gesture = true, blocked = true)
        )
    }

    @Test
    fun `only the clicked redirector target is allowed`() {
        assertEquals(
            NavigationDecision.BLOCK,
            decide("https://evil.example/pop", page = "https://www.youtube.com/redirect?q=https%3A%2F%2Fexample.org%2Farticle", clickedTargetMatches = false)
        )
        assertTrue(
            NavigationPolicy.matchesRedirectTarget(external, external)
        )
        assertFalse(
            NavigationPolicy.matchesRedirectTarget("https://evil.example/", external)
        )
    }

    @Test
    fun `host parsing handles malformed and missing urls`() {
        assertTrue(NavigationPolicy.isWebUrl("https://www.youtube.com/watch?v=1"))
        assertFalse(NavigationPolicy.isWebUrl("not a url"))
        assertFalse(NavigationPolicy.isWebUrl(null))
        assertFalse(NavigationPolicy.isWebUrl("ftp://example.org/file"))
        assertEquals(null, NavigationPolicy.hostOf(null))
        assertEquals(null, NavigationPolicy.hostOf(""))
    }

    @Test
    fun `youtube host check covers subdomains but not lookalikes`() {
        assertTrue(NavigationPolicy.isYoutubeHost("www.youtube.com"))
        assertTrue(NavigationPolicy.isYoutubeHost("music.youtube.com"))
        assertFalse(NavigationPolicy.isYoutubeHost("notyoutube.com"))
    }
}
