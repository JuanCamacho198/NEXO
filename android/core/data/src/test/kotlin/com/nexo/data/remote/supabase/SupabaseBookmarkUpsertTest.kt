package com.nexo.data.remote.supabase

import com.nexo.data.remote.sync.SyncFailureKind
import com.nexo.data.remote.sync.classifySyncFailure
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.exceptions.RestException
import io.github.jan.supabase.postgrest.Postgrest
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Runs [SupabaseProgressDataSource.upsertBookmark] through a real supabase-kt
 * client on a mock HTTP engine, so the request PostgREST receives and the
 * exception it raises are the SDK's own.
 */
class SupabaseBookmarkUpsertTest {
    private val requests = mutableListOf<HttpRequestData>()
    private val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun upsertBookmark_conflictsOnPrimaryKey() =
        runBlocking {
            serve(HttpStatusCode.Created, "[]")

            SupabaseProgressDataSource().upsertBookmark(row())

            val request = requests.single()
            assertEquals(HttpMethod.Post, request.method)
            assertTrue(request.url.encodedPath.endsWith("/bookmarks"))
            assertEquals("id", request.url.parameters["on_conflict"])
        }

    @Test
    fun upsertBookmark_sameSpotUnderAnotherId_isRejectedNotTransient() =
        runBlocking {
            serve(
                HttpStatusCode.Conflict,
                """{"code":"23505","details":"Key (user_id, book_id, COALESCE(cfi_location, ''::text))=(u, b, c) already exists.",""" +
                    """"hint":null,"message":"duplicate key value violates unique constraint \"idx_bm_active\""}""",
            )

            try {
                SupabaseProgressDataSource().upsertBookmark(row())
                fail("a unique violation must surface as an exception")
            } catch (e: RestException) {
                assertEquals(409, e.statusCode)
                assertEquals(SyncFailureKind.Rejected, classifySyncFailure(e))
            }
        }

    private fun serve(
        status: HttpStatusCode,
        body: String,
    ) {
        val client: SupabaseClient =
            createSupabaseClient("https://test.supabase.co", "anon-key") {
                httpEngine =
                    MockEngine { request ->
                        requests += request
                        respond(body, status, jsonHeaders)
                    }
                install(Postgrest)
            }
        mockkObject(SupabaseClientProvider)
        every { SupabaseClientProvider.client } returns client
    }

    private fun row() =
        BookmarkRow(
            id = "0b6f4c2e-7a51-4c1d-9e2a-5d8f3b7c1a90",
            userId = "user-1",
            bookId = "book-1",
            cfiLocation = "pdfpage:4",
            updatedAt = "2026-12-05T10:00:00.000Z",
        )
}
