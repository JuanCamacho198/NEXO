package com.nexo.data.remote.supabase

import com.nexo.data.local.entity.BookEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class UserBookStateTest {
    private val t1 = "2026-12-10T10:00:00.000Z"
    private val t2 = "2026-12-10T11:00:00.000Z"
    private val t0 = "2026-12-10T09:00:00.000Z"
    private val ms1 = 1_796_896_800_000L
    private val ms2 = ms1 + 3_600_000L
    private val ms0 = ms1 - 3_600_000L

    private fun book(
        rating: Int? = 3,
        ratingAt: Long? = ms1,
        status: String? = "completed",
        statusAt: Long? = ms1,
        favorite: Boolean = false,
        favoriteAt: Long? = ms1,
    ) = BookEntity(
        id = "b1",
        title = "T",
        author = null,
        coverPath = null,
        filePath = "/b.epub",
        format = "epub",
        userRating = rating,
        ratingUpdatedAtEpochMillis = ratingAt,
        readingStatus = status,
        readingStatusUpdatedAtEpochMillis = statusAt,
        isFavorite = favorite,
        favoriteUpdatedAtEpochMillis = favoriteAt,
        updatedAtEpochMillis = ms1,
        userId = "u",
    )

    private fun remote(
        rating: Double? = null,
        ratingAt: String? = null,
        status: String? = null,
        statusAt: String? = null,
        favorite: Boolean? = null,
        favoriteAt: String? = null,
    ) = UserBookStateRow("b1", t2, rating, ratingAt, status, statusAt, favorite, favoriteAt)

    @Test
    fun `older remote stamp is ignored`() {
        val local = book()
        val merged = local.mergeRemoteUserState(remote(rating = 5.0, ratingAt = t0, status = "reading", statusAt = t0, favorite = true, favoriteAt = t0))
        assertSame(local, merged)
    }

    @Test
    fun `equal remote stamp is ignored`() {
        val local = book()
        assertSame(local, local.mergeRemoteUserState(remote(rating = 5.0, ratingAt = t1)))
    }

    @Test
    fun `newer remote stamp is applied`() {
        val merged = book().mergeRemoteUserState(remote(rating = 5.0, ratingAt = t2, favorite = true, favoriteAt = t2, status = "to_read", statusAt = t2))
        assertEquals(10, merged.userRating)
        assertEquals(ms2, merged.ratingUpdatedAtEpochMillis)
        assertEquals("to_read", merged.readingStatus)
        assertEquals(true, merged.isFavorite)
    }

    @Test
    fun `newer remote null clears the field`() {
        val merged = book().mergeRemoteUserState(remote(rating = null, ratingAt = t2, status = null, statusAt = t2))
        assertNull(merged.userRating)
        assertNull(merged.readingStatus)
        assertEquals(ms2, merged.readingStatusUpdatedAtEpochMillis)
    }

    @Test
    fun `rating change does not touch status or favorite`() {
        val local = book(favorite = true)
        val merged = local.mergeRemoteUserState(remote(rating = 1.0, ratingAt = t2, status = "reading", statusAt = t0))
        assertEquals(2, merged.userRating)
        assertEquals("completed", merged.readingStatus)
        assertEquals(ms1, merged.readingStatusUpdatedAtEpochMillis)
        assertEquals(true, merged.isFavorite)
    }

    @Test
    fun `unstamped remote field is ignored and stamped remote beats unstamped local`() {
        val local = book(rating = 2, ratingAt = null)
        val merged = local.mergeRemoteUserState(remote(rating = 4.0, ratingAt = t0, status = "reading", statusAt = null))
        assertEquals(8, merged.userRating)
        assertEquals("completed", merged.readingStatus)
    }

    @Test
    fun `push patch carries value, stamp and updated_at`() {
        val patch = userBookStatePatch(UserBookStatePush("b1", UserBookStateField.RATING, 4.5, t1), t2)
        assertEquals(JsonPrimitive(4.5), patch["rating"])
        assertEquals(JsonPrimitive(t1), patch["rating_updated_at"])
        assertEquals(JsonPrimitive(t2), patch["updated_at"])
        assertEquals(3, patch.size)
    }

    @Test
    fun `push patch uses the right columns and null values`() {
        val status = userBookStatePatch(UserBookStatePush("b1", UserBookStateField.STATUS, null, t1), t2)
        assertEquals(JsonNull, status["reading_status"])
        assertEquals(JsonPrimitive(t1), status["reading_status_updated_at"])
        val favorite = userBookStatePatch(UserBookStatePush("b1", UserBookStateField.FAVORITE, true, t1), t2)
        assertEquals(JsonPrimitive(true), favorite["is_favorite"])
        assertEquals(JsonPrimitive(t1), favorite["favorite_updated_at"])
        val text = userBookStatePatch(UserBookStatePush("b1", UserBookStateField.STATUS, "to_read", t1), t2)
        assertEquals(JsonPrimitive("to_read"), text["reading_status"])
    }

    @Test
    fun `guarded filter quotes the stamp so an offset survives`() {
        assertEquals(
            "(rating_updated_at.is.null,rating_updated_at.lt.\"2026-12-10T10:00:00+00:00\")",
            guardedStampFilter("rating_updated_at", "2026-12-10T10:00:00+00:00"),
        )
    }

    @Test
    fun `wire stars convert to half-units from any JSON spelling`() {
        val json = Json { ignoreUnknownKeys = true }

        fun parse(raw: String) = halfUnitsFromStars(json.decodeFromString<UserBookStateRow>("""{"id":"b","updated_at":"$t1","rating":$raw}""").rating)
        assertEquals(6, parse("3"))
        assertEquals(6, parse("3.0"))
        assertEquals(9, parse("4.5"))
        assertEquals(1, parse("0.5"))
        assertEquals(10, parse("5"))
        assertNull(parse("null"))
    }

    @Test
    fun `out-of-range wire ratings are rejected`() {
        assertNull(halfUnitsFromStars(0.0))
        assertNull(halfUnitsFromStars(-1.0))
        assertNull(halfUnitsFromStars(5.5))
        assertNull(halfUnitsFromStars(6.0))
        assertNull(halfUnitsFromStars(null))
    }

    @Test
    fun `half-units become stars on the wire`() {
        assertEquals(0.5, starsFromHalfUnits(1), 0.0)
        assertEquals(4.0, starsFromHalfUnits(8), 0.0)
        assertEquals(4.5, starsFromHalfUnits(9), 0.0)
        assertEquals(5.0, starsFromHalfUnits(10), 0.0)
    }

    @Test
    fun `remote half star applies as half-units`() {
        val merged = book().mergeRemoteUserState(remote(rating = 4.5, ratingAt = t2))
        assertEquals(9, merged.userRating)
    }
}
