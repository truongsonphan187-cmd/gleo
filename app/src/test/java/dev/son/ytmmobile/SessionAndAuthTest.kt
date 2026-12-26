// SPDX-License-Identifier: GPL-3.0-only
package dev.son.ytmmobile

import dev.son.ytmmobile.api.InnerTubeClient
import dev.son.ytmmobile.auth.LoginHosts
import dev.son.ytmmobile.auth.Session
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SessionAndAuthTest {

    @Test
    fun sapisidHashHeaderMatchesSpec() {
        val session = Session(cookie = "SAPISID=abc123; __Secure-1PAPISID=def456; OTHER=1")
        val header = session.authorization("https://music.youtube.com", nowSec = 1_700_000_000L)
        val expected1 = Session.sha1Hex("1700000000 abc123 https://music.youtube.com")
        val expected2 = Session.sha1Hex("1700000000 def456 https://music.youtube.com")
        assertEquals("SAPISIDHASH 1700000000_$expected1 SAPISID1PHASH 1700000000_$expected2", header)
        assertTrue(session.hasAuthCookie())
    }

    @Test
    fun cookieRotationUpdatesOnlyValidYoutubeCookies() {
        val s = Session(cookie = "SAPISID=old; SIDCC=v1; KEEP=yes")
        val updated = s.withUpdatedCookies(
            listOf(
                "SIDCC=v2; Domain=.youtube.com; Path=/; Secure",
                "__Secure-1PSIDTS=fresh; Domain=.youtube.com; Path=/",
                "SAPISID=; Domain=.youtube.com; Max-Age=0",
                "EVIL=1; Domain=.example.org; Path=/",
                "EXPIRED=1; Domain=.youtube.com; Expires=Thu, 01 Jan 2020 00:00:00 GMT",
            ),
            currentYear = 2026L,
        )
        assertNotNull(updated)
        assertEquals("old", updated!!.cookieValue("SAPISID"))
        assertEquals("v2", updated.cookieValue("SIDCC"))
        assertEquals("fresh", updated.cookieValue("__Secure-1PSIDTS"))
        assertEquals("yes", updated.cookieValue("KEEP"))
        assertNull(updated.cookieValue("EVIL"))
        assertNull(updated.cookieValue("EXPIRED"))
    }

    @Test
    fun mergeCookieStringsDeduplicates() {
        val merged = Session.mergeCookieStrings("A=1; B=2", "B=3; SAPISID=xyz")
        val s = Session(cookie = merged)
        assertEquals("1", s.cookieValue("A"))
        assertEquals("3", s.cookieValue("B"))
        assertEquals("xyz", s.cookieValue("SAPISID"))
    }

    @Test
    fun loginHostAllowlistHandlesVnAndRejectsSpoofs() {
        assertEquals("music.youtube.com", LoginHosts.allowedHost(LoginHosts.HOME_URL))
        assertEquals("accounts.google.com", LoginHosts.allowedHost(LoginHosts.SIGN_IN_URL))
        assertEquals("accounts.google.com.vn", LoginHosts.allowedHost("https://accounts.google.com.vn/ServiceLogin"))
        assertEquals("myaccount.google.com", LoginHosts.allowedHost("https://myaccount.google.com/intro"))
        assertEquals("m.youtube.com", LoginHosts.allowedHost("https://m.youtube.com/"))
        assertEquals("gds.google.com", LoginHosts.allowedHost("https://gds.google.com/web/chip"))

        listOf(
            null,
            "",
            "http://music.youtube.com/",
            "https://music.youtube.com.evil.com/",
            "https://accounts.google.com@evil.com/",
            "https://evil.com\\@music.youtube.com/",
            "https://music.youtube.com:8443/",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "https://accounts.google.evil.example.com/",
        ).forEach { assertNull("Should reject $it", LoginHosts.allowedHost(it)) }
    }

    @Test
    fun detectsSignedOutResponseContext() {
        val out = JSONObject(
            """{"responseContext":{"serviceTrackingParams":[{"service":"GFEEDBACK","params":[{"key":"logged_in","value":"0"}]}]}}"""
        )
        val ok = JSONObject(
            """{"responseContext":{"serviceTrackingParams":[{"service":"GFEEDBACK","params":[{"key":"logged_in","value":"1"}]}]}}"""
        )
        assertTrue(InnerTubeClient.isLoggedOutResponse(out))
        assertFalse(InnerTubeClient.isLoggedOutResponse(ok))
    }
}
