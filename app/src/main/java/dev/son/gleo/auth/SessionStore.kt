// SPDX-License-Identifier: GPL-3.0-only
// Session signing and cookie rotation adapted from grapedjuice/ytm-rs 6a6d49b (webmusic.rs).
package dev.son.gleo.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Session(
    val cookie: String,
    val sessionIndex: Int = 0,
    val pageId: String? = null,
    val visitorData: String? = null,
    val accountName: String? = null,
    val accountPhoto: String? = null,
    val countryCode: String? = null,
    val loginId: Long = nextLoginId(),
) {
    fun cookieValue(name: String): String? =
        cookie.split(';')
            .asSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("$name=") }
            ?.substringAfter('=')
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    fun hasAuthCookie(): Boolean =
        cookieValue("SAPISID") != null || cookieValue("__Secure-1PAPISID") != null

    fun authorization(origin: String, nowSec: Long = System.currentTimeMillis() / 1000L): String {
        val schemes = listOf(
            "SAPISIDHASH" to "SAPISID",
            "SAPISID1PHASH" to "__Secure-1PAPISID",
            "SAPISID3PHASH" to "__Secure-3PAPISID",
        )
        val parts = schemes.mapNotNull { (scheme, key) ->
            val sid = cookieValue(key) ?: return@mapNotNull null
            val digest = sha1Hex("$nowSec $sid $origin")
            "$scheme ${nowSec}_$digest"
        }
        require(parts.isNotEmpty()) { "Signed-in session has no SAPISID cookie" }
        return parts.joinToString(" ")
    }

    fun onChannel(newPageId: String?): Session = copy(pageId = newPageId)

    /**
     * Applies YouTube-wide Set-Cookie headers to keep rotated session cookies fresh.
     * Returns a new Session if any cookie changed, or null otherwise.
     */
    fun withUpdatedCookies(setCookies: List<String>, currentYear: Long = 1970L + (System.currentTimeMillis() / 1000L) / 31_556_952L): Session? {
        if (setCookies.isEmpty()) return null
        val jar = linkedMapOf<String, String>()
        for (kv in cookie.split(';')) {
            val trimmed = kv.trim()
            val eq = trimmed.indexOf('=')
            if (eq > 0) jar[trimmed.substring(0, eq).trim()] = trimmed.substring(eq + 1).trim()
        }
        var changed = false
        for (line in setCookies) {
            val parts = line.split(';')
            val pair = parts.firstOrNull()?.trim() ?: continue
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val name = pair.substring(0, eq).trim()
            val value = pair.substring(eq + 1).trim()
            val attrs = parts.drop(1).mapNotNull { attr ->
                val i = attr.indexOf('=')
                if (i > 0) attr.substring(0, i).trim().lowercase() to attr.substring(i + 1).trim() else null
            }.toMap()
            val domain = attrs["domain"]?.trimStart('.')?.lowercase()
            val wide = domain == "youtube.com"
            val maxAgeGone = attrs["max-age"]?.toLongOrNull()?.let { it <= 0L } == true
            val expiresGone = attrs["expires"]?.let { exp ->
                Regex("\\b(\\d{4})\\b").find(exp)?.groupValues?.get(1)?.toLongOrNull()?.let { it < currentYear }
            } == true
            if (!wide || value.isEmpty() || maxAgeGone || expiresGone) continue
            if (jar[name] != value) {
                jar[name] = value
                changed = true
            }
        }
        if (!changed) return null
        val merged = jar.entries.joinToString("; ") { "${it.key}=${it.value}" }
        return copy(cookie = merged)
    }

    fun toJson(): JSONObject = JSONObject()
        .put("cookie", cookie)
        .put("sessionIndex", sessionIndex)
        .apply {
            pageId?.let { put("pageId", it) }
            visitorData?.let { put("visitorData", it) }
            accountName?.let { put("accountName", it) }
            accountPhoto?.let { put("accountPhoto", it) }
            countryCode?.let { put("countryCode", it) }
        }

    companion object {
        private val counter = AtomicLong(1)
        fun nextLoginId(): Long = counter.getAndIncrement()

        fun fromJson(obj: JSONObject): Session? {
            val cookie = obj.optString("cookie")
            if (cookie.isBlank()) return null
            return Session(
                cookie = cookie,
                sessionIndex = obj.optInt("sessionIndex", 0),
                pageId = obj.optString("pageId").ifBlank { null },
                visitorData = obj.optString("visitorData").ifBlank { null },
                accountName = obj.optString("accountName").ifBlank { null },
                accountPhoto = obj.optString("accountPhoto").ifBlank { null },
                countryCode = obj.optString("countryCode").ifBlank { null },
            )
        }

        fun mergeCookieStrings(vararg raw: String?): String {
            val jar = linkedMapOf<String, String>()
            for (src in raw) {
                if (src.isNullOrBlank()) continue
                for (kv in src.split(';')) {
                    val trimmed = kv.trim()
                    val eq = trimmed.indexOf('=')
                    if (eq > 0) {
                        val k = trimmed.substring(0, eq).trim()
                        val v = trimmed.substring(eq + 1).trim()
                        if (k.isNotEmpty() && v.isNotEmpty()) jar[k] = v
                    }
                }
            }
            return jar.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        internal fun sha1Hex(input: String): String {
            val bytes = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
            val out = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                out.append(Character.forDigit((b.toInt() shr 4) and 0xF, 16))
                out.append(Character.forDigit(b.toInt() and 0xF, 16))
            }
            return out.toString()
        }
    }
}

interface SessionStorage {
    val session: StateFlow<Session?>
    val epoch: Long
    fun current(): Session? = session.value
    fun save(session: Session)
    fun updateIfSameLogin(loginId: Long, transform: (Session) -> Session?)
    fun clear()
}

class InMemorySessionStore(initial: Session? = null) : SessionStorage {
    private val _session = MutableStateFlow(initial)
    override val session: StateFlow<Session?> = _session.asStateFlow()
    private val _epoch = AtomicLong(0)
    override val epoch: Long get() = _epoch.get()

    @Synchronized
    override fun save(session: Session) {
        _session.value = session
        _epoch.incrementAndGet()
    }

    @Synchronized
    override fun updateIfSameLogin(loginId: Long, transform: (Session) -> Session?) {
        val cur = _session.value ?: return
        if (cur.loginId != loginId) return
        val next = transform(cur) ?: return
        _session.value = next
    }

    @Synchronized
    override fun clear() {
        _session.value = null
        _epoch.incrementAndGet()
    }
}

class AndroidSessionStore(context: Context) : SessionStorage {
    private val prefs = context.applicationContext.getSharedPreferences("gleo_auth_vault", Context.MODE_PRIVATE)
    private val _session = MutableStateFlow(loadEncrypted())
    override val session: StateFlow<Session?> = _session.asStateFlow()
    private val _epoch = AtomicLong(0)
    override val epoch: Long get() = _epoch.get()

    @Synchronized
    override fun save(session: Session) {
        persistEncrypted(session)
        _session.value = session
        _epoch.incrementAndGet()
    }

    @Synchronized
    override fun updateIfSameLogin(loginId: Long, transform: (Session) -> Session?) {
        val cur = _session.value ?: return
        if (cur.loginId != loginId) return
        val next = transform(cur) ?: return
        persistEncrypted(next)
        _session.value = next
    }

    @Synchronized
    override fun clear() {
        prefs.edit { clear() }
        _session.value = null
        _epoch.incrementAndGet()
        runCatching {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
        }
    }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun persistEncrypted(session: Session) {
        runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val encrypted = cipher.doFinal(session.toJson().toString().toByteArray(Charsets.UTF_8))
            prefs.edit {
                putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                putString("blob", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            }
        }
    }

    private fun loadEncrypted(): Session? = runCatching {
        val ivStr = prefs.getString("iv", null) ?: return null
        val blobStr = prefs.getString("blob", null) ?: return null
        val iv = Base64.decode(ivStr, Base64.NO_WRAP)
        val blob = Base64.decode(blobStr, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        val plain = String(cipher.doFinal(blob), Charsets.UTF_8)
        Session.fromJson(JSONObject(plain))?.takeIf { it.hasAuthCookie() }
    }.getOrNull()

    companion object {
        private const val KEY_ALIAS = "gleo_session_aes_gcm_v1"
    }
}
