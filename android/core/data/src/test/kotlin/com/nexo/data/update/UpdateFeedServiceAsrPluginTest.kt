package com.nexo.data.update

import com.nexo.domain.update.UpdateFeedFetch
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateFeedServiceAsrPluginTest {
    @Test
    fun `parses latest-android json with asrPlugin field`() =
        runTest {
            val payload =
                """
                {
                  "version": "0.8.4",
                  "versionCode": 804,
                  "notes": "Release notes",
                  "pubDate": "2026-12-27T00:00:00Z",
                  "channel": "stable",
                  "assets": [
                    {
                      "url": "https://example.com/nexo-0.8.4.apk",
                      "abi": "arm64-v8a",
                      "size": 45000000,
                      "sha256": "abc123"
                    }
                  ],
                  "asrPlugin": {
                    "version": "1.0.0",
                    "versionCode": 10000,
                    "url": "https://example.com/nexo-asr-plugin-arm64.apk",
                    "size": 28311552,
                    "sha256": "deadbeef"
                  }
                }
                """.trimIndent()
            val service = serviceWithBody(payload)

            val feed = service.fetch()
            assertTrue(feed is UpdateFeedFetch.Found)
            assertEquals("0.8.4", (feed as UpdateFeedFetch.Found).version)

            val plugin = service.fetchAsrPluginRelease()
            assertNotNull(plugin)
            requireNotNull(plugin)
            assertEquals("1.0.0", plugin.version)
            assertEquals(10000, plugin.versionCode)
            assertEquals("https://example.com/nexo-asr-plugin-arm64.apk", plugin.url)
            assertEquals(28_311_552L, plugin.size)
            assertEquals("deadbeef", plugin.sha256)
        }

    @Test
    fun `parses latest-android json without asrPlugin field`() =
        runTest {
            val payload =
                """
                {
                  "version": "0.8.4",
                  "versionCode": 804,
                  "assets": [
                    {
                      "url": "https://example.com/nexo-0.8.4.apk",
                      "size": 45000000
                    }
                  ]
                }
                """.trimIndent()
            val service = serviceWithBody(payload)

            val feed = service.fetch()
            assertTrue(feed is UpdateFeedFetch.Found)
            assertNull(service.fetchAsrPluginRelease())
        }

    private fun serviceWithBody(body: String): UpdateFeedService {
        val client =
            HttpClient(
                MockEngine {
                    respond(
                        content = body,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                },
            )
        return UpdateFeedService(client = client, feedUrl = "https://example.com/latest-android.json")
    }
}
