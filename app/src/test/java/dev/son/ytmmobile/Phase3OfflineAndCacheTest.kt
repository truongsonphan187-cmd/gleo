// SPDX-License-Identifier: GPL-3.0-only
package dev.son.ytmmobile

import dev.son.ytmmobile.storage.AudioCache
import dev.son.ytmmobile.storage.KeptPlaylist
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Phase3OfflineAndCacheTest {

    @Test
    fun audioCacheLruEvictsOldestFilesFirst() {
        val dir = Files.createTempDirectory("ytm_audio_cache_test").toFile()
        try {
            val f1 = File(dir, "old11111111.audio").apply { writeBytes(ByteArray(1000)); setLastModified(1000L) }
            val f2 = File(dir, "mid22222222.audio").apply { writeBytes(ByteArray(1000)); setLastModified(2000L) }
            val f3 = File(dir, "new33333333.audio").apply { writeBytes(ByteArray(1000)); setLastModified(3000L) }
            val cache = AudioCache(dir) { 1 }
            assertEquals(3000L, cache.usedBytes())

            // Trim down to 2000 bytes -> oldest (f1) must be evicted
            cache.trimToCap(2000L)
            assertFalse(f1.exists())
            assertTrue(f2.exists())
            assertTrue(f3.exists())
            assertEquals(2000L, cache.usedBytes())

            cache.clear()
            assertEquals(0L, cache.usedBytes())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun keptPlaylistJsonRoundTrip() {
        val kp = KeptPlaylist(
            id = "PLtest123",
            title = "Nhạc Việt Chill",
            isAlbum = false,
            trackIds = listOf("aaaaaaaaaaa", "bbbbbbbbbbb"),
        )
        val restored = KeptPlaylist.fromJson(kp.toJson())
        assertEquals(kp, restored)
    }
}
