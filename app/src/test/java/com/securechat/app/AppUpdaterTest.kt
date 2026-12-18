package com.securechat.app

import com.securechat.app.update.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun parseReleaseJsonReturnsUpdateWhenBuildTagIsNewer() {
        val json = """
            {
              "tag_name": "build-5",
              "name": "SecureChat 1.0.5",
              "body": "Faster cross-network calls",
              "assets": [
                {
                  "name": "SecureChat.apk",
                  "size": 52428800,
                  "browser_download_url": "https://github.com/rony1action/SecureChat/releases/download/build-5/SecureChat.apk"
                }
              ]
            }
        """.trimIndent()

        val update = AppUpdater.parseReleaseJson(json, installedVersionCode = 4L)
        assertNotNull(update)
        assertEquals(5L, update!!.code)
        assertEquals("SecureChat 1.0.5", update.name)
        assertEquals(52428800L, update.sizeBytes)
        assertEquals("Faster cross-network calls", update.notes)
        assertEquals(
            "https://github.com/rony1action/SecureChat/releases/download/build-5/SecureChat.apk",
            update.apkUrl
        )

        assertNull(AppUpdater.parseReleaseJson(json, installedVersionCode = 5L))
        assertNull(AppUpdater.parseReleaseJson(json, installedVersionCode = 6L))
    }

    @Test
    fun parseReleaseJsonReturnsNullWhenAssetMissingOrTagInvalid() {
        val noAsset = """{"tag_name":"build-7","name":"v7","assets":[{"name":"other.zip","browser_download_url":"https://x/y"}]}"""
        assertNull(AppUpdater.parseReleaseJson(noAsset, installedVersionCode = 1L))

        val badTag = """{"tag_name":"v1.0","name":"v1","assets":[{"name":"SecureChat.apk","browser_download_url":"https://x/y.apk"}]}"""
        assertNull(AppUpdater.parseReleaseJson(badTag, installedVersionCode = 0L))
    }
}
