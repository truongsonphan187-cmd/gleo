// SPDX-License-Identifier: GPL-3.0-only
package dev.son.ytmmobile

import dev.son.ytmmobile.update.AppUpdater
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun semverComparisonHandlesMultiDigitAndPrefix() {
        assertTrue(AppUpdater.isNewerVersion("v1.0.2", "1.0.1"))
        assertTrue(AppUpdater.isNewerVersion("1.10.0", "1.2.9"))
        assertTrue(AppUpdater.isNewerVersion("2.0.0", "1.9.9"))
        assertFalse(AppUpdater.isNewerVersion("v1.0.2", "1.0.2"))
        assertFalse(AppUpdater.isNewerVersion("1.0.1", "1.0.2"))
        assertFalse(AppUpdater.isNewerVersion("0.9.9", "1.0.0"))
    }

    @Test
    fun parsesGithubReleaseJsonAndRejectsForeignHosts() {
        val sampleSha = "A773F22918F283CC8FDECC88159FEDD99217125FA103C159346E1F47A3C8E27A"
        val json = JSONObject(
            """{
              "tag_name": "v1.0.3",
              "draft": false,
              "prerelease": false,
              "html_url": "https://github.com/truongsonphan187-cmd/ytm-rs-android/releases/tag/v1.0.3",
              "body": "Bug fixes\nSHA-256: $sampleSha",
              "assets": [
                {
                  "name": "evil.apk",
                  "size": 1234,
                  "browser_download_url": "https://evil.example.com/evil.apk"
                },
                {
                  "name": "Gleo-1.0.3.apk",
                  "size": 4913605,
                  "browser_download_url": "https://github.com/truongsonphan187-cmd/ytm-rs-android/releases/download/v1.0.3/Gleo-1.0.3.apk"
                }
              ]
            }"""
        )
        val info = AppUpdater.parseReleaseJson(json)
        assertNotNull(info)
        assertEquals("1.0.3", info!!.version)
        assertEquals("Gleo-1.0.3.apk", info.apkName)
        assertEquals(4913605L, info.apkSizeBytes)
        assertEquals(sampleSha, info.expectedSha256)
        assertTrue(AppUpdater.isAllowedDownloadUrl(info.apkUrl))
        assertFalse(AppUpdater.isAllowedDownloadUrl("https://evil.example.com/evil.apk"))
        assertFalse(AppUpdater.isAllowedDownloadUrl("http://github.com/a.apk"))
    }

    @Test
    fun liveGithubLatestReleaseFetchWorks() {
        assumeTrue(System.getenv("LIVE_MUSIC_TEST") == "1")
        val latest = AppUpdater.fetchLatestRelease()
        assertNotNull("Expected live latest GitHub release", latest)
        assertTrue("Expected APK asset URL", latest!!.apkUrl.endsWith(".apk"))
        assertTrue("Expected valid semver >= 1.0.0", AppUpdater.isNewerVersion(latest.version, "0.9.0"))
    }
}
