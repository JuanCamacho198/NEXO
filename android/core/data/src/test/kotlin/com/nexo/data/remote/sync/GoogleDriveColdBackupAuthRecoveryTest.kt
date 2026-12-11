package com.nexo.data.remote.sync

import com.google.api.client.http.HttpRequestInitializer
import com.google.api.client.http.LowLevelHttpRequest
import com.google.api.client.http.LowLevelHttpResponse
import com.google.api.client.json.gson.GsonFactory
import com.google.api.client.testing.http.MockHttpTransport
import com.google.api.client.testing.http.MockLowLevelHttpRequest
import com.google.api.client.testing.http.MockLowLevelHttpResponse
import com.google.api.services.drive.Drive
import com.nexo.data.remote.drive.DriveTokenPair
import com.nexo.data.remote.drive.InMemoryDriveTokenStore
import com.nexo.domain.error.AppError
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class GoogleDriveColdBackupAuthRecoveryTest {
    private class Call(
        val url: String,
        val authorization: String?,
    )

    private val calls = mutableListOf<Call>()
    private val tokenStore = InMemoryDriveTokenStore()

    private val transport =
        object : MockHttpTransport() {
            override fun buildRequest(
                method: String,
                url: String,
            ): LowLevelHttpRequest =
                object : MockLowLevelHttpRequest(url) {
                    override fun execute(): LowLevelHttpResponse {
                        val auth = getFirstHeaderValue("Authorization")
                        calls += Call(url, auth)
                        val response = MockLowLevelHttpResponse().setContentType("application/json")
                        return if (auth == "Bearer fresh") {
                            response
                                .addHeader("Location", "https://www.googleapis.com/upload/drive/v3/files?upload_id=1")
                                .setContent("""{"id":"x","name":"nexo_cold_backup.json","files":[]}""")
                        } else {
                            response.setStatusCode(401).setContent("""{"error":{"code":401}}""")
                        }
                    }
                }
        }

    @Before
    fun setUp() {
        GoogleDriveStorageRemoteDataSource.__resetGDriveFolderCache()
        tokenStore.persist(DriveTokenPair(accessToken = "stale", refreshToken = "r"))
    }

    private fun source(refresher: (suspend () -> Result<String>)? = null): GoogleDriveStorageRemoteDataSource {
        val initializer =
            HttpRequestInitializer { request ->
                tokenStore.accessToken()?.let { request.headers.setAuthorization("Bearer $it") }
            }
        val drive = Drive.Builder(transport, GsonFactory.getDefaultInstance(), initializer).setApplicationName("NEXO").build()
        return GoogleDriveStorageRemoteDataSource(drive, tokenRefresher = refresher)
    }

    @Test
    fun coldBackupUpload_afterRefresh_reachesDriveWithFreshSharedStoreToken() =
        runBlocking {
            val source = source()
            val path = DriveColdBackupService.coldBackupPath("user-1")

            try {
                source.upload(path, "{}".toByteArray())
                fail("stale token must be rejected")
            } catch (expected: AppError) {
                assertEquals("AUTH_EXPIRED", expected.code)
            }

            tokenStore.persist(DriveTokenPair(accessToken = "fresh", refreshToken = "r"))
            calls.clear()
            source.upload(path, "{}".toByteArray())

            assertTrue(calls.isNotEmpty())
            assertTrue(calls.all { it.url.startsWith("https://www.googleapis.com/") })
            assertTrue(calls.all { it.authorization == "Bearer fresh" })
            assertTrue(calls.any { it.url.contains("upload/drive/v3/files") })
        }

    @Test
    fun upload_withExpiredToken_refreshesAfterFolderLookup401AndSucceedsOnFirstCall() =
        runBlocking {
            var refreshes = 0
            val source =
                source {
                    refreshes++
                    tokenStore.persist(DriveTokenPair(accessToken = "fresh", refreshToken = "r"))
                    Result.success("fresh")
                }

            source.upload(DriveColdBackupService.coldBackupPath("user-1"), "{}".toByteArray())

            assertEquals(1, refreshes)
            assertEquals("Bearer stale", calls.first().authorization)
            assertTrue(calls.drop(1).all { it.authorization == "Bearer fresh" })
            assertTrue(calls.any { it.url.contains("upload/drive/v3/files") })
        }
}
