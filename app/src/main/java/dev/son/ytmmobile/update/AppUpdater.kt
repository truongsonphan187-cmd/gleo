// SPDX-License-Identifier: GPL-3.0-only
package dev.son.ytmmobile.update

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.core.net.toUri
import dev.son.ytmmobile.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

data class ReleaseInfo(
    val version: String,
    val tagName: String,
    val apkName: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val releaseNotes: String,
    val htmlUrl: String,
    val expectedSha256: String? = null,
)

sealed interface UpdateCheckResult {
    data class Available(val release: ReleaseInfo) : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data object Failed : UpdateCheckResult
}

/**
 * Zero-server self-updater backed directly by GitHub Releases (free public API + CDN).
 * Checks at most once per 6 hours automatically, verifies HTTPS host & optional SHA-256,
 * downloads into private cache, and hands off to Android's native PackageInstaller via FileProvider.
 */
class AppUpdater(private val context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("ytm_updater", Context.MODE_PRIVATE)
    private val updatesDir = File(appContext.cacheDir, "updates")

    fun cleanupOldApks() {
        runCatching {
            updatesDir.listFiles()?.forEach { f ->
                if (f.isFile && (f.name.endsWith(".apk") || f.name.endsWith(".part"))) {
                    if (System.currentTimeMillis() - f.lastModified() > 24L * 60L * 60L * 1000L) {
                        f.delete()
                    }
                }
            }
        }
    }

    fun shouldAutoCheck(): Boolean {
        val last = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        return System.currentTimeMillis() - last >= AUTO_CHECK_INTERVAL_MS
    }

    fun dismissVersion(version: String) {
        prefs.edit { putString(KEY_DISMISSED_VERSION, version) }
    }

    suspend fun checkForUpdate(
        manual: Boolean = false,
        currentVersion: String = BuildConfig.VERSION_NAME,
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        if (!manual && !shouldAutoCheck()) return@withContext UpdateCheckResult.UpToDate
        runCatching {
            val release = fetchLatestRelease()
            prefs.edit { putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()) }
            if (release == null) return@runCatching UpdateCheckResult.Failed
            if (!isNewerVersion(release.version, currentVersion)) {
                return@runCatching UpdateCheckResult.UpToDate
            }
            if (!manual && prefs.getString(KEY_DISMISSED_VERSION, null) == release.version) {
                return@runCatching UpdateCheckResult.UpToDate
            }
            UpdateCheckResult.Available(release)
        }.getOrElse {
            UpdateCheckResult.Failed
        }
    }

    suspend fun downloadApk(
        release: ReleaseInfo,
        onProgress: (Float) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        require(isAllowedDownloadUrl(release.apkUrl)) { "Untrusted update download host" }
        updatesDir.mkdirs()
        // Clear stale APKs before downloading the new one so cache never bloats.
        updatesDir.listFiles()?.forEach { it.delete() }

        val safeFileName = release.apkName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .ifBlank { "Gleo-${release.version}.apk" }
        val tmp = File(updatesDir, "$safeFileName.part")
        val dest = File(updatesDir, safeFileName)

        val digest = MessageDigest.getInstance("SHA-256")
        val conn = (URL(release.apkUrl).openConnection() as HttpsURLConnection)
        try {
            conn.connectTimeout = 12_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", USER_AGENT)
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("Download HTTP $code")
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
            var downloaded = 0L
            val buf = ByteArray(32 * 1024)
            FileOutputStream(tmp).use { out ->
                conn.inputStream.use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        downloaded += n
                        if (total > 0L) {
                            onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        } finally {
            conn.disconnect()
        }

        val actualSha = digest.digest().joinToString("") { "%02X".format(it) }
        val expected = release.expectedSha256?.uppercase()
        if (!expected.isNullOrBlank() && actualSha != expected) {
            tmp.delete()
            throw IOException("APK checksum mismatch")
        }

        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
        onProgress(1f)
        dest
    }

    fun canInstallPackages(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            appContext.packageManager.canRequestPackageInstalls()
        } else true

    fun unknownSourcesSettingsIntent(): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            "package:${appContext.packageName}".toUri(),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun installApkIntent(apkFile: File): Intent {
        val contentUri = FileProvider.getUriForFile(
            appContext,
            "${appContext.packageName}.fileprovider",
            apkFile,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    companion object {
        const val REPO = "truongsonphan187-cmd/ytm-rs-android"
        private const val LATEST_RELEASE_API = "https://api.github.com/repos/$REPO/releases/latest"
        private const val USER_AGENT = "Gleo/${BuildConfig.VERSION_NAME}"
        private const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L
        private const val KEY_LAST_CHECK_MS = "last_check_ms"
        private const val KEY_DISMISSED_VERSION = "dismissed_version"

        private val SHA256_REGEX = Regex("""\b([0-9A-Fa-f]{64})\b""")

        internal fun fetchLatestRelease(): ReleaseInfo? {
            val fromApi = runCatching {
                val conn = (URL(LATEST_RELEASE_API).openConnection() as HttpsURLConnection)
                try {
                    conn.connectTimeout = 8_000
                    conn.readTimeout = 10_000
                    conn.setRequestProperty("Accept", "application/vnd.github+json")
                    conn.setRequestProperty("User-Agent", USER_AGENT)
                    if (conn.responseCode !in 200..299) return@runCatching null
                    val text = conn.inputStream.bufferedReader().use { it.readText() }
                    parseReleaseJson(JSONObject(text))
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            if (fromApi != null) return fromApi

            // Rate-limit-free fallback via github.com/releases/latest 302 redirect (handles shared 4G CGNAT IPs).
            val conn = (URL("https://github.com/$REPO/releases/latest").openConnection() as HttpsURLConnection)
            return try {
                conn.connectTimeout = 8_000
                conn.readTimeout = 10_000
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", USER_AGENT)
                val loc = conn.getHeaderField("Location").orEmpty()
                val tag = loc.substringAfter("/releases/tag/", "").substringBefore('?').trim()
                if (tag.isBlank()) return null
                val ver = normalizeVersion(tag)
                if (ver.isBlank()) return null
                ReleaseInfo(
                    version = ver,
                    tagName = tag,
                    apkName = "Gleo-$ver.apk",
                    apkUrl = "https://github.com/$REPO/releases/download/$tag/Gleo-$ver.apk",
                    apkSizeBytes = 0L,
                    releaseNotes = "",
                    htmlUrl = "https://github.com/$REPO/releases/tag/$tag",
                )
            } finally {
                conn.disconnect()
            }
        }

        internal fun parseReleaseJson(json: JSONObject): ReleaseInfo? {
            if (json.optBoolean("draft", false) || json.optBoolean("prerelease", false)) return null
            val tag = json.optString("tag_name").trim()
            if (tag.isBlank()) return null
            val version = normalizeVersion(tag)
            if (version.isBlank()) return null

            val assets = json.optJSONArray("assets") ?: return null
            var apkAsset: JSONObject? = null
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                val name = a.optString("name")
                val url = a.optString("browser_download_url")
                if (name.endsWith(".apk", ignoreCase = true) && isAllowedDownloadUrl(url)) {
                    apkAsset = a
                    break
                }
            }
            val chosen = apkAsset ?: return null
            val body = json.optString("body").trim()
            val sha = SHA256_REGEX.find(body)?.groupValues?.getOrNull(1)?.uppercase()
            return ReleaseInfo(
                version = version,
                tagName = tag,
                apkName = chosen.optString("name"),
                apkUrl = chosen.optString("browser_download_url"),
                apkSizeBytes = chosen.optLong("size", 0L),
                releaseNotes = body,
                htmlUrl = json.optString("html_url"),
                expectedSha256 = sha,
            )
        }

        internal fun normalizeVersion(raw: String): String =
            raw.trim().removePrefix("v").removePrefix("V").substringBefore('-').trim()

        internal fun isNewerVersion(remote: String, current: String): Boolean {
            val rParts = normalizeVersion(remote).split('.').map { it.toIntOrNull() ?: 0 }
            val cParts = normalizeVersion(current).split('.').map { it.toIntOrNull() ?: 0 }
            val len = maxOf(rParts.size, cParts.size)
            for (i in 0 until len) {
                val r = rParts.getOrElse(i) { 0 }
                val c = cParts.getOrElse(i) { 0 }
                if (r != c) return r > c
            }
            return false
        }

        internal fun isAllowedDownloadUrl(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            return runCatching {
                val u = URL(url)
                val host = u.host.lowercase()
                u.protocol == "https" && (
                    host == "github.com" ||
                        host == "release-assets.githubusercontent.com" ||
                        host == "objects.githubusercontent.com" ||
                        host.endsWith(".githubusercontent.com")
                    )
            }.getOrDefault(false)
        }
    }
}
