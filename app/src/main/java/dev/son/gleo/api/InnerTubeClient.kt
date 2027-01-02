// SPDX-License-Identifier: GPL-3.0-only
// InnerTube WEB_REMIX transport adapted from grapedjuice/ytm-rs 6a6d49b (ytmapi.rs, webmusic.rs).
package dev.son.gleo.api

import dev.son.gleo.auth.Session
import dev.son.gleo.auth.SessionStorage
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection

class ApiHttpException(val status: Int, val serverMessage: String = "") :
    IOException("HTTP $status${if (serverMessage.isNotBlank()) ": $serverMessage" else ""}")

class SessionExpiredException : IOException("YouTube session expired")

class InnerTubeClient(
    private val sessions: SessionStorage,
    private val localeProvider: () -> Pair<String, String> = { "vi" to "VN" },
) {
    private data class WebConfig(
        val version: String,
        val visitorData: String,
        val countryCode: String?,
        val fetchedAtMs: Long,
    )

    @Volatile
    private var webConfig: WebConfig? = null
    private val webLock = Any()
    private val lastWebFailMs = AtomicLong(0L)
    private val lastRotateMs = AtomicLong(0L)
    private val signedOutFlag = AtomicBoolean(false)

    fun isSignedIn(): Boolean = sessions.current()?.hasAuthCookie() == true
    fun currentSession(): Session? = sessions.current()

    /**
     * Resolves `(hl, gl)` cleanly: display language (`hl`) always follows app settings,
     * while region country (`gl`) prioritizes the signed-in Google/YouTube account country,
     * then YouTube Music's detected geo country (`GL`), before falling back to system locale.
     */
    fun locale(): Pair<String, String> {
        val (hl, fallbackGl) = localeProvider()
        val accountGl = normalizeCountryCode(sessions.current()?.countryCode)
        val detectedGl = normalizeCountryCode(webConfig?.countryCode)
        val gl = accountGl ?: detectedGl ?: normalizeCountryCode(fallbackGl) ?: "US"
        return hl to gl
    }

    /**
     * Ensures the user's Google/YouTube account country (or region country in guest mode)
     * is detected before loading Explore or localized Charts.
     */
    fun resolveCountryCode(): String {
        val curSession = sessions.current()
        normalizeCountryCode(curSession?.countryCode)?.let { return it }
        if (curSession != null && curSession.hasAuthCookie()) {
            val detected = runCatching { fetchAccountCountry(curSession) }.getOrNull()
            if (detected != null) {
                sessions.updateIfSameLogin(curSession.loginId) { it.copy(countryCode = detected) }
                return detected
            }
        }
        val cfg = ensureWebConfig(forceFresh = false)
        return normalizeCountryCode(cfg.countryCode) ?: locale().second
    }

    fun takeSignedOut(): Boolean = signedOutFlag.getAndSet(false)

    private fun ensureWebConfig(forceFresh: Boolean): WebConfig {
        val now = System.currentTimeMillis()
        val cached = webConfig
        val stale = forceFresh || cached == null ||
            cached.visitorData.isBlank() ||
            (now - cached.fetchedAtMs > WEB_REFRESH_MS)
        if (!stale) return cached!!
        val backingOff = !forceFresh && (now - lastWebFailMs.get() < 30_000L)
        if (backingOff && cached != null) return cached

        synchronized(webLock) {
            val recheck = webConfig
            if (!forceFresh && recheck != null && recheck.visitorData.isNotBlank() &&
                (System.currentTimeMillis() - recheck.fetchedAtMs <= WEB_REFRESH_MS)
            ) {
                return recheck
            }
            return runCatching { fetchWebConfig() }
                .onSuccess { webConfig = it }
                .onFailure { lastWebFailMs.set(System.currentTimeMillis()) }
                .getOrElse { recheck ?: WebConfig(FALLBACK_VERSION, "", null, 0L) }
        }
    }

    private fun fetchWebConfig(): WebConfig {
        val conn = openConnection(ORIGIN)
        try {
            conn.setRequestProperty("User-Agent", WEB_UA)
            conn.setRequestProperty("Cookie", CONSENT_COOKIE)
            val code = conn.responseCode
            if (code !in 200..299) throw ApiHttpException(code)
            val yec = extractSetCookies(conn).firstNotNullOfOrNull { line ->
                val v = line.substringAfter("__Secure-YEC=", "").substringBefore(';').trim()
                v.takeIf { it.isNotEmpty() && line.trimStart().startsWith("__Secure-YEC=") }
            }
            val html = conn.inputStream.bufferedReader().use { it.readText() }
            val visitor = yec
                ?: between(html, "\"VISITOR_DATA\":\"", "\"")
                ?: ""
            val version = between(html, "\"INNERTUBE_CLIENT_VERSION\":\"", "\"")
                ?: between(html, "\"INNERTUBE_CONTEXT_CLIENT_VERSION\":\"", "\"")
                ?: FALLBACK_VERSION
            val country = extractCountryFromHtml(html)
            return WebConfig(version, visitor, country, System.currentTimeMillis())
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchAccountCountry(session: Session): String? {
        val conn = openConnection(ORIGIN)
        try {
            conn.setRequestProperty("User-Agent", WEB_UA)
            conn.setRequestProperty("Cookie", session.cookie)
            val code = conn.responseCode
            if (code !in 200..299) return null
            val html = conn.inputStream.bufferedReader().use { it.readText() }
            return extractCountryFromHtml(html)
        } finally {
            conn.disconnect()
        }
    }

    fun visitorData(forceFresh: Boolean = false): String = ensureWebConfig(forceFresh).visitorData

    fun call(endpoint: String, body: JSONObject, auth: Boolean): JSONObject {
        val session = if (auth) sessions.current() else null
        return callWith(endpoint, body, session)
    }

    fun callSignedIn(endpoint: String, body: JSONObject): JSONObject {
        val session = sessions.current() ?: throw SessionExpiredException()
        return callWith(endpoint, body, session)
    }

    fun callAsGoogleAccount(endpoint: String, body: JSONObject): JSONObject {
        val session = sessions.current() ?: throw SessionExpiredException()
        return callWith(endpoint, body, session.onChannel(null))
    }

    fun callWith(endpoint: String, body: JSONObject, session: Session?): JSONObject {
        var lastError: Exception? = null
        val delays = if (session != null) longArrayOf(0L, 600L, 1800L) else longArrayOf(0L, 450L, 1400L)
        for ((attempt, delayMs) in delays.withIndex()) {
            if (delayMs > 0L) Thread.sleep(delayMs)
            val forceFresh = session == null && (attempt == delays.lastIndex || (lastError as? ApiHttpException)?.status == 400)
            try {
                return callOnce(endpoint, JSONObject(body.toString()), session, forceFresh)
            } catch (e: ApiHttpException) {
                lastError = e
                val retryable = e.status in setOf(403, 429, 500, 502, 503, 504) || (session == null && e.status == 400)
                if (!retryable || attempt == delays.lastIndex) throw e
            }
        }
        throw lastError ?: IOException("Request failed")
    }

    private fun callOnce(endpoint: String, payload: JSONObject, session: Session?, forceFresh: Boolean): JSONObject {
        val cfg = ensureWebConfig(forceFresh)
        val liveSession = session?.let { asked ->
            sessions.current()?.takeIf { it.loginId == asked.loginId }?.let { cur ->
                if (cur.pageId == asked.pageId) cur else cur.onChannel(asked.pageId)
            } ?: asked
        }
        val visitor = liveSession?.visitorData?.takeIf { it.isNotBlank() } ?: cfg.visitorData
        val (hl, gl) = locale()
        val tz = TimeZone.getDefault()
        val client = JSONObject()
            .put("clientName", "WEB_REMIX")
            .put("clientVersion", cfg.version)
            .put("platform", "DESKTOP")
            .put("originalUrl", ORIGIN)
            .put("hl", hl)
            .put("gl", gl)
            .put("timeZone", tz.id)
            .put("utcOffsetMinutes", tz.getOffset(System.currentTimeMillis()) / 60_000)
        if (visitor.isNotBlank()) client.put("visitorData", visitor)

        payload.put(
            "context",
            JSONObject()
                .put("client", client)
                .put("request", JSONObject().put("useSsl", true))
                .put("user", JSONObject().put("lockedSafetyMode", false))
        )

        val conn = openConnection("$ORIGIN/youtubei/v1/$endpoint?prettyPrint=false")
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("User-Agent", WEB_UA)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Origin", ORIGIN)
            conn.setRequestProperty("X-Origin", ORIGIN)
            conn.setRequestProperty("Referer", "$ORIGIN/")
            conn.setRequestProperty("X-YouTube-Client-Name", "67")
            conn.setRequestProperty("X-YouTube-Client-Version", cfg.version)
            if (visitor.isNotBlank()) conn.setRequestProperty("X-Goog-Visitor-Id", visitor)

            if (liveSession != null) {
                signConnection(conn, liveSession, ORIGIN)
            } else {
                conn.setRequestProperty("Cookie", CONSENT_COOKIE)
            }

            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            if (liveSession != null) {
                ingestCookies(liveSession, conn)
            }
            val text = readResponseBody(conn, code)
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(text).optJSONObject("error")?.optString("message").orEmpty() }.getOrDefault("")
                throw ApiHttpException(code, msg)
            }
            val json = JSONObject(text)
            if (liveSession != null && isLoggedOutResponse(json)) {
                signedOutFlag.set(true)
            }
            return json
        } finally {
            conn.disconnect()
        }
    }

    fun getSignedIn(url: String, query: List<Pair<String, String>>): Boolean {
        val session = sessions.current() ?: return false
        val sep = if ('?' in url) "&" else "?"
        val full = if (query.isEmpty()) url else buildString {
            append(url)
            append(sep)
            query.forEachIndexed { idx, (k, v) ->
                if (idx > 0) append('&')
                append(URLEncoder.encode(k, "UTF-8"))
                append('=')
                append(URLEncoder.encode(v, "UTF-8"))
            }
        }
        val conn = openConnection(full)
        try {
            conn.setRequestProperty("User-Agent", WEB_UA)
            conn.setRequestProperty("Origin", ORIGIN)
            conn.setRequestProperty("X-Origin", ORIGIN)
            conn.setRequestProperty("Referer", "$ORIGIN/")
            signConnection(conn, session, ORIGIN)
            val code = conn.responseCode
            ingestCookies(session, conn)
            return code in 200..299
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Validates captured sign-in cookies against YouTube and extracts datasyncId (brand channel),
     * SESSION_INDEX, and signed-in VISITOR_DATA (ported from ytmapi.rs:session_from_cookie).
     */
    fun sessionFromCookie(rawCookie: String): Session {
        val conn = openConnection("https://www.youtube.com/results?search_query=")
        try {
            conn.setRequestProperty("User-Agent", WEB_UA)
            conn.setRequestProperty("Cookie", rawCookie)
            val code = conn.responseCode
            val setCookies = extractSetCookies(conn)
            val html = readResponseBody(conn, code)
            if (code !in 200..299) throw ApiHttpException(code)
            if (!html.contains("\"USER_SESSION_ID\":\"")) {
                throw SessionExpiredException()
            }
            val datasync = between(html, "\"datasyncId\":\"", "\"")
            val pageId = datasync?.let { d ->
                val parts = d.split("||", limit = 2)
                if (parts.size == 2 && parts[1].isNotEmpty()) parts[0].ifBlank { null } else null
            }
            val sessionIndex = between(html, "\"SESSION_INDEX\":\"", "\"")?.toIntOrNull() ?: 0
            val visitor = between(html, "\"VISITOR_DATA\":\"", "\"")?.ifBlank { null }
            val country = extractCountryFromHtml(html)
            var session = Session(
                cookie = rawCookie,
                sessionIndex = sessionIndex,
                pageId = pageId,
                visitorData = visitor,
                countryCode = country,
            )
            session.withUpdatedCookies(setCookies)?.let { session = it }
            if (!session.hasAuthCookie()) throw SessionExpiredException()
            return session
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Refreshes Google session cookies via RotateCookies (at most once per 60s).
     */
    fun rotateCookies(): Boolean {
        val session = sessions.current() ?: return false
        val now = System.currentTimeMillis()
        if (now - lastRotateMs.get() < 60_000L) return true
        lastRotateMs.set(now)
        val conn = openConnection("https://accounts.youtube.com/RotateCookies")
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("User-Agent", WEB_UA)
            conn.setRequestProperty("Origin", "https://accounts.youtube.com")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Cookie", session.cookie)
            conn.outputStream.use { it.write("""[000,"-000000000000000000"]""".toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code == 401) {
                signedOutFlag.set(true)
                return false
            }
            if (code in 200..299) {
                ingestCookies(session, conn)
                return true
            }
            return false
        } finally {
            conn.disconnect()
        }
    }

    private fun signConnection(conn: HttpsURLConnection, session: Session, origin: String) {
        conn.setRequestProperty("Cookie", session.cookie)
        conn.setRequestProperty("Authorization", session.authorization(origin))
        conn.setRequestProperty("X-Goog-AuthUser", session.sessionIndex.toString())
        session.pageId?.let { conn.setRequestProperty("X-Goog-PageId", it) }
    }

    private fun ingestCookies(session: Session, conn: HttpsURLConnection) {
        val lines = extractSetCookies(conn)
        if (lines.isEmpty()) return
        sessions.updateIfSameLogin(session.loginId) { cur -> cur.withUpdatedCookies(lines) }
    }

    companion object {
        const val ORIGIN = "https://music.youtube.com"
        const val WEB_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
        private const val FALLBACK_VERSION = "1.20261006.10.00"
        private const val CONSENT_COOKIE = "SOCS=CAISAiAD"
        private const val WEB_REFRESH_MS = 24L * 60L * 60L * 1000L

        internal fun openConnection(url: String): HttpsURLConnection =
            (URL(url).openConnection() as HttpsURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                instanceFollowRedirects = true
            }

        internal fun extractSetCookies(conn: HttpsURLConnection): List<String> =
            conn.headerFields.entries
                .filter { it.key.equals("Set-Cookie", ignoreCase = true) }
                .flatMap { it.value }

        internal fun readResponseBody(conn: HttpsURLConnection, code: Int): String {
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            return stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        }

        internal fun between(haystack: String, prefix: String, suffix: String): String? {
            val start = haystack.indexOf(prefix)
            if (start < 0) return null
            val from = start + prefix.length
            val end = haystack.indexOf(suffix, from)
            if (end < 0) return null
            return haystack.substring(from, end)
        }

        internal fun normalizeCountryCode(raw: String?): String? {
            val code = raw?.trim()?.uppercase(java.util.Locale.ROOT) ?: return null
            if (code.length != 2 || code == "ZZ") return null
            return if (code[0] in 'A'..'Z' && code[1] in 'A'..'Z') code else null
        }

        internal fun extractCountryFromHtml(html: String): String? =
            normalizeCountryCode(between(html, "\"GL\":\"", "\""))
                ?: normalizeCountryCode(between(html, "\"INNERTUBE_CONTEXT_GL\":\"", "\""))

        internal fun isLoggedOutResponse(json: JSONObject): Boolean {
            val services = json.optJSONObject("responseContext")?.optJSONArray("serviceTrackingParams") ?: return false
            for (i in 0 until services.length()) {
                val params = services.optJSONObject(i)?.optJSONArray("params") ?: continue
                for (j in 0 until params.length()) {
                    val p = params.optJSONObject(j) ?: continue
                    if (p.optString("key") == "logged_in" && p.optString("value") == "0") return true
                }
            }
            return false
        }
    }
}
