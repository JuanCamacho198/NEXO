package com.nexo.data.remote.addons

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexo.data.local.AppDatabase
import com.nexo.data.local.entity.AddonEntity
import com.nexo.data.remote.supabase.parseAddonPush
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val REFRESH_USER = "user-1"
private const val REFRESH_URL_A = "https://a.example.com/manifest.json"
private const val REFRESH_URL_B = "https://b.example.com/manifest.json"

internal fun refreshManifest(
    version: String,
    id: String = "my-addon",
    name: String = "My Addon",
): String =
    """{"id":"$id","version":"$version","name":"$name","types":["book"],""" +
        """"catalogs":[{"type":"book","id":"main","name":"Main catalog"}],""" +
        """"resources":["catalog",{"name":"meta","types":["book"]}]}"""

private class HandlerTransport(
    private val handler: suspend (String, String?) -> AddonResource,
) : AddonHttpTransport {
    val requests = mutableListOf<Pair<String, String?>>()

    override suspend fun fetch(
        url: String,
        ifNoneMatch: String?,
    ): AddonResource {
        requests += url to ifNoneMatch
        return handler(url, ifNoneMatch)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AddonRefreshTest {
    private lateinit var db: AppDatabase
    private lateinit var consent: InMemoryAddonConsentStore
    private var clock = 50_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        consent = InMemoryAddonConsentStore()
        clock = 50_000L
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun registry(transport: AddonHttpTransport): AddonRegistry {
        val outbox =
            AddonOutbox(
                outboxDao = db.syncOutboxDao(),
                addonDao = db.addonDao(),
                consent = consent,
                currentUserId = { REFRESH_USER },
            )
        return AddonRegistry(
            dao = db.addonDao(),
            transport = transport,
            consent = consent,
            now = { clock },
            syncOutbox = outbox,
        )
    }

    private fun row(
        url: String,
        manifest: String = refreshManifest("1.0.0"),
        etag: String? = "\"etag-1\"",
        checkedAt: Long = 0L,
        updatedAt: Long = 1_000L,
    ) = AddonEntity(
        id = AddonId.fromUrl(url),
        url = url,
        manifestJson = manifest,
        enabled = false,
        addedAt = 111L,
        position = 5,
        updatedAtEpochMillis = updatedAt,
        manifestEtag = etag,
        manifestCheckedAt = checkedAt,
    )

    @Test
    fun `304 keeps the manifest and updates checked at and health without outbox or listeners`() =
        runBlocking {
            val url = REFRESH_URL_A
            val id = AddonId.fromUrl(url)
            val initial = refreshManifest("1.0.0")
            db.addonDao().upsert(row(url, manifest = initial))
            val transport =
                HandlerTransport { _, _ ->
                    AddonResource(304, null, ByteArray(0), etag = "\"etag-1\"")
                }
            val subject = registry(transport)
            var notifications = 0
            subject.addOnChangedListener { notifications += 1 }

            val summary = subject.refreshManifests()

            assertEquals(
                AddonRefreshSummary(total = 1, attempted = 1, updated = 0, notModified = 1, failed = 0, skipped = 0),
                summary,
            )
            assertEquals(listOf(url to "\"etag-1\""), transport.requests)
            val stored = db.addonDao().getById(id)!!
            assertEquals(initial, stored.manifestJson)
            assertEquals("\"etag-1\"", stored.manifestEtag)
            assertEquals(clock, stored.manifestCheckedAt)
            assertNull(stored.lastErrorCode)
            assertEquals(clock, stored.lastOkAt)
            assertEquals(1_000L, stored.updatedAtEpochMillis)
            assertTrue(db.syncOutboxDao().getPendingItems(REFRESH_USER).isEmpty())
            assertEquals(1, notifications)
            assertEquals(AddonHealth.OK, subject.listInstalled().single().health)
        }

    @Test
    fun `200 changed updates manifest etag stamp and outbox while preserving local fields and consent`() =
        runBlocking {
            val url = REFRESH_URL_A
            val id = AddonId.fromUrl(url)
            val initial = refreshManifest("1.0.0")
            val updated = refreshManifest("2.0.0", name = "My Addon v2")
            db.addonDao().upsert(row(url, manifest = initial, updatedAt = 1_000L))
            consent.recordConsent(id)
            val transport =
                HandlerTransport { _, _ ->
                    AddonResource(200, "application/json", updated.toByteArray(Charsets.UTF_8), etag = "\"etag-2\"")
                }
            val subject = registry(transport)
            var notifications = 0
            subject.addOnChangedListener { notifications += 1 }

            val summary = subject.refreshManifests()

            assertEquals(
                AddonRefreshSummary(total = 1, attempted = 1, updated = 1, notModified = 0, failed = 0, skipped = 0),
                summary,
            )
            assertEquals(listOf(url to "\"etag-1\""), transport.requests)
            val stored = db.addonDao().getById(id)!!
            assertEquals(updated, stored.manifestJson)
            assertEquals("\"etag-2\"", stored.manifestEtag)
            assertEquals(clock, stored.manifestCheckedAt)
            assertNull(stored.lastErrorCode)
            assertEquals(clock, stored.lastOkAt)
            assertTrue(stored.updatedAtEpochMillis > 1_000L)
            assertFalse(stored.enabled)
            assertEquals(5, stored.position)
            assertEquals(111L, stored.addedAt)
            assertTrue(consent.hasConsent(id))
            assertEquals(1, notifications)

            val outbox = db.syncOutboxDao().getPendingItems(REFRESH_USER).single()
            assertEquals("ADDON", outbox.entityType)
            val payload = parseAddonPush(outbox.payloadJson)!!
            assertEquals("2.0.0", JSONObject(payload.manifestJson).getString("version"))
            assertEquals(5, payload.position)
            assertFalse(payload.enabled)
        }

    @Test
    fun `200 unchanged refreshes etag and health without outbox or stamp bump`() =
        runBlocking {
            val url = REFRESH_URL_A
            val id = AddonId.fromUrl(url)
            val initial = refreshManifest("1.0.0")
            db.addonDao().upsert(row(url, manifest = initial, updatedAt = 1_000L))
            val transport =
                HandlerTransport { _, _ ->
                    AddonResource(200, "application/json", initial.toByteArray(Charsets.UTF_8), etag = "\"etag-2\"")
                }
            val subject = registry(transport)
            var notifications = 0
            subject.addOnChangedListener { notifications += 1 }

            val summary = subject.refreshManifests()

            assertEquals(
                AddonRefreshSummary(total = 1, attempted = 1, updated = 0, notModified = 1, failed = 0, skipped = 0),
                summary,
            )
            val stored = db.addonDao().getById(id)!!
            assertEquals(initial, stored.manifestJson)
            assertEquals("\"etag-2\"", stored.manifestEtag)
            assertEquals(clock, stored.manifestCheckedAt)
            assertEquals(clock, stored.lastOkAt)
            assertEquals(1_000L, stored.updatedAtEpochMillis)
            assertTrue(db.syncOutboxDao().getPendingItems(REFRESH_USER).isEmpty())
            assertEquals(1, notifications)
        }

    @Test
    fun `invalid manifest keeps old manifest and records health error`() =
        runBlocking {
            val url = REFRESH_URL_A
            val id = AddonId.fromUrl(url)
            val initial = refreshManifest("1.0.0")
            db.addonDao().upsert(row(url, manifest = initial, etag = "\"etag-1\"", checkedAt = 0L))
            val transport =
                HandlerTransport { _, _ ->
                    AddonResource(200, "application/json", """{"id":"my-addon"}""".toByteArray(Charsets.UTF_8))
                }
            val subject = registry(transport)

            val summary = subject.refreshManifests()

            assertEquals(
                AddonRefreshSummary(total = 1, attempted = 1, updated = 0, notModified = 0, failed = 1, skipped = 0),
                summary,
            )
            val stored = db.addonDao().getById(id)!!
            assertEquals(initial, stored.manifestJson)
            assertEquals("\"etag-1\"", stored.manifestEtag)
            assertEquals(0L, stored.manifestCheckedAt)
            assertEquals(AddonFetchErrorCode.INVALID_MANIFEST.wireCode, stored.lastErrorCode)
            assertEquals(clock, stored.lastErrorAt)
            assertTrue(db.syncOutboxDao().getPendingItems(REFRESH_USER).isEmpty())
        }

    @Test
    fun `changed manifest id keeps old manifest and records health error`() =
        runBlocking {
            val url = REFRESH_URL_A
            val id = AddonId.fromUrl(url)
            val initial = refreshManifest("1.0.0")
            db.addonDao().upsert(row(url, manifest = initial))
            val transport =
                HandlerTransport { _, _ ->
                    val hijacked = refreshManifest("2.0.0", id = "someone-else")
                    AddonResource(200, "application/json", hijacked.toByteArray(Charsets.UTF_8), etag = "\"etag-2\"")
                }
            val subject = registry(transport)

            val summary = subject.refreshManifests()

            assertEquals(
                AddonRefreshSummary(total = 1, attempted = 1, updated = 0, notModified = 0, failed = 1, skipped = 0),
                summary,
            )
            val stored = db.addonDao().getById(id)!!
            assertEquals(initial, stored.manifestJson)
            assertEquals("\"etag-1\"", stored.manifestEtag)
            assertEquals(AddonHealthCodes.MANIFEST_ID_CHANGED, stored.lastErrorCode)
            assertEquals(clock, stored.lastErrorAt)
            assertTrue(db.syncOutboxDao().getPendingItems(REFRESH_USER).isEmpty())
        }

    @Test
    fun `transport failure keeps old manifest records health and continues other addons`() =
        runBlocking {
            val idA = AddonId.fromUrl(REFRESH_URL_A)
            val idB = AddonId.fromUrl(REFRESH_URL_B)
            val initial = refreshManifest("1.0.0")
            val updated = refreshManifest("2.0.0")
            db.addonDao().upsert(row(REFRESH_URL_A, manifest = initial))
            db.addonDao().upsert(row(REFRESH_URL_B, manifest = initial, etag = null))
            val transport =
                HandlerTransport { url, _ ->
                    if (url == REFRESH_URL_A) {
                        throw AddonFetchException(AddonFetchErrorCode.NETWORK, "offline")
                    }
                    AddonResource(200, "application/json", updated.toByteArray(Charsets.UTF_8), etag = "\"etag-b\"")
                }
            val subject = registry(transport)

            val summary = subject.refreshManifests()

            assertEquals(
                AddonRefreshSummary(total = 2, attempted = 2, updated = 1, notModified = 0, failed = 1, skipped = 0),
                summary,
            )
            val storedA = db.addonDao().getById(idA)!!
            assertEquals(initial, storedA.manifestJson)
            assertEquals(AddonFetchErrorCode.NETWORK.wireCode, storedA.lastErrorCode)
            assertEquals(clock, storedA.lastErrorAt)
            val storedB = db.addonDao().getById(idB)!!
            assertEquals(updated, storedB.manifestJson)
            assertEquals("\"etag-b\"", storedB.manifestEtag)
            assertNull(storedB.lastErrorCode)
        }

    @Test
    fun `non-2xx keeps old manifest and records status health code`() =
        runBlocking {
            val url = REFRESH_URL_A
            val id = AddonId.fromUrl(url)
            val initial = refreshManifest("1.0.0")
            db.addonDao().upsert(row(url, manifest = initial))
            val transport =
                HandlerTransport { _, _ ->
                    AddonResource(500, "application/json", "{}".toByteArray(Charsets.UTF_8))
                }
            val subject = registry(transport)

            val summary = subject.refreshManifests()

            assertEquals(
                AddonRefreshSummary(total = 1, attempted = 1, updated = 0, notModified = 0, failed = 1, skipped = 0),
                summary,
            )
            val stored = db.addonDao().getById(id)!!
            assertEquals(initial, stored.manifestJson)
            assertEquals(AddonHealthCodes.refreshStatus(500), stored.lastErrorCode)
            assertEquals(clock, stored.lastErrorAt)
        }

    @Test
    fun `non-forced refresh is gated by the 24h ttl and force bypasses it`() =
        runBlocking {
            val url = REFRESH_URL_A
            val id = AddonId.fromUrl(url)
            val initial = refreshManifest("1.0.0")
            db.addonDao().upsert(row(url, manifest = initial, checkedAt = 10_000L))
            val transport =
                HandlerTransport { _, _ ->
                    AddonResource(304, null, ByteArray(0), etag = "\"etag-1\"")
                }
            val subject = registry(transport)

            clock = 10_000L + ADDON_MANIFEST_REFRESH_TTL_MS - 1
            assertEquals(
                AddonRefreshSummary(total = 1, attempted = 0, updated = 0, notModified = 0, failed = 0, skipped = 1),
                subject.refreshManifests(force = false),
            )
            assertTrue(transport.requests.isEmpty())

            clock = 10_000L + ADDON_MANIFEST_REFRESH_TTL_MS
            assertEquals(1, subject.refreshManifests(force = false).attempted)
            assertEquals(1, transport.requests.size)
            assertEquals(clock, db.addonDao().getById(id)!!.manifestCheckedAt)

            assertEquals(
                AddonRefreshSummary(total = 1, attempted = 0, updated = 0, notModified = 0, failed = 0, skipped = 1),
                subject.refreshManifests(force = false),
            )
            assertEquals(1, subject.refreshManifests(force = true).attempted)
            assertEquals(2, transport.requests.size)
        }
}
