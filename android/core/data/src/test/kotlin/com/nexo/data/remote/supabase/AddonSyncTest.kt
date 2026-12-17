package com.nexo.data.remote.supabase

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexo.data.local.AppDatabase
import com.nexo.data.local.entity.AddonEntity
import com.nexo.data.local.entity.SyncEntityType
import com.nexo.data.local.entity.SyncOutboxEntity
import com.nexo.data.remote.addons.AddonId
import com.nexo.data.remote.addons.AddonOutbox
import com.nexo.data.remote.addons.InMemoryAddonConsentStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val USER = "user-1"
private const val URL = "https://example.com/manifest.json"
private const val MANIFEST =
    """{"id":"my-addon","version":"3.0.0","name":"My Addon","types":["book"],""" +
        """"catalogs":[{"type":"book","id":"main","name":"Main catalog"}],""" +
        """"resources":["catalog",{"name":"meta","types":["book"]}]}"""

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AddonSyncTest {
    private lateinit var db: AppDatabase
    private lateinit var consent: InMemoryAddonConsentStore
    private lateinit var dataSource: SupabaseAddonDataSource
    private lateinit var sync: AddonSync

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        consent = InMemoryAddonConsentStore()
        dataSource = mockk(relaxed = true)
        sync = AddonSync(db.addonDao(), consent, dataSource)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun addonId() = AddonId.fromUrl(URL)

    private fun manifestObject(): JsonObject = Json.parseToJsonElement(MANIFEST) as JsonObject

    private fun remote(
        updatedAt: String = "2026-12-16T10:00:05Z",
        deletedAt: String? = null,
        url: String = URL,
        addonId: String = AddonId.fromUrl(url),
        manifest: JsonObject? = manifestObject(),
        enabled: Boolean = true,
        position: Int = 3,
        streamConsent: Boolean = false,
        libraryMetaConsent: Boolean = false,
        syncedAt: String = "2026-12-16T10:00:05Z",
    ) = RemoteAddonRow(
        addonId = addonId,
        url = url,
        manifestJson = manifest,
        enabled = enabled,
        position = position,
        streamConsent = streamConsent,
        libraryMetaConsent = libraryMetaConsent,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        syncedAt = syncedAt,
    )

    @Test
    fun `payload roundtrip, manifest object required and wire row uses snake case columns`() {
        val push =
            AddonPush(
                addonId = addonId(),
                url = URL,
                manifestJson = MANIFEST,
                enabled = false,
                position = 2,
                streamConsent = true,
                libraryMetaConsent = false,
                updatedAt = "2026-12-16T10:00:05Z",
            )
        assertEquals(push, parseAddonPush(push.toPayload()))

        val row = push.toRow(USER)
        assertEquals(USER, row.getValue("user_id").toString().trim('"'))
        assertEquals(addonId(), row.getValue("addon_id").toString().trim('"'))
        assertEquals("false", row.getValue("enabled").toString())
        assertEquals("2", row.getValue("position").toString())
        assertEquals("true", row.getValue("stream_consent").toString())
        assertEquals("null", row.getValue("deleted_at").toString())
        assertTrue(row.getValue("manifest_json") is JsonObject)
        assertFalse(row.containsKey("manifest_etag"))
        assertFalse(row.containsKey("manifest_checked_at"))
        assertFalse(row.containsKey("last_error_code"))
        assertFalse(row.containsKey("last_ok_at"))

        val malformed = JSONObject(push.toPayload()).put("manifestJson", "not-an-object").toString()
        assertNull(parseAddonPush(malformed))
    }

    @Test
    fun `push sends parsed payload and drops malformed manifest object`() =
        runBlocking {
            val push =
                AddonPush(
                    addonId = addonId(),
                    url = URL,
                    manifestJson = MANIFEST,
                    enabled = true,
                    position = 0,
                    streamConsent = false,
                    libraryMetaConsent = false,
                    updatedAt = "2026-12-16T10:00:05Z",
                )
            val item =
                SyncOutboxEntity(
                    id = "o1",
                    entityType = SyncEntityType.ADDON.name,
                    entityId = addonId(),
                    operation = "UPDATE",
                    payloadJson = push.toPayload(),
                    createdAtEpochMillis = 1L,
                    userId = USER,
                )

            assertTrue(sync.push(item, USER))
            coVerify { dataSource.pushAddon(USER, push) }

            val bad = item.copy(payloadJson = """{"addonId":"x","url":"https://example.com","manifestJson":"bad","updatedAt":"2026-12-16T10:00:05Z"}""")
            assertFalse(sync.push(bad, USER))
        }

    @Test
    fun `pull applies newer remote row preserving local addedAt and writes consents`() =
        runBlocking {
            db.addonDao().upsert(
                AddonEntity(
                    id = addonId(),
                    url = URL,
                    manifestJson = MANIFEST,
                    enabled = true,
                    addedAt = 123L,
                    position = 0,
                    updatedAtEpochMillis = 1_000L,
                ),
            )
            val remote =
                remote(
                    updatedAt = "2026-12-16T10:00:05Z",
                    enabled = false,
                    position = 4,
                    streamConsent = true,
                    libraryMetaConsent = true,
                )
            coEvery { dataSource.fetchChangesSince(USER, null) } returns AddonChanges(listOf(remote))

            val max = sync.pull(USER, null)

            assertEquals("2026-12-16T10:00:05Z", max)
            val row = db.addonDao().getById(addonId())!!
            assertEquals(123L, row.addedAt)
            assertFalse(row.enabled)
            assertEquals(4, row.position)
            assertEquals(remoteStampMillis(remote.updatedAt), row.updatedAtEpochMillis)
            assertTrue(consent.hasConsent(addonId()))
            assertTrue(consent.hasLibraryMetaConsent(addonId()))
            assertEquals(remoteStampMillis(remote.updatedAt), consent.consentUpdatedAt(addonId()))
        }

    @Test
    fun `pull preserves local-only manifest refresh and health columns`() =
        runBlocking {
            db.addonDao().upsert(
                AddonEntity(
                    id = addonId(),
                    url = URL,
                    manifestJson = MANIFEST,
                    enabled = true,
                    addedAt = 123L,
                    position = 0,
                    updatedAtEpochMillis = 1_000L,
                    manifestEtag = "\"local-etag\"",
                    manifestCheckedAt = 2_000L,
                    lastErrorCode = "STATUS",
                    lastErrorAt = 3_000L,
                    lastOkAt = 4_000L,
                ),
            )
            coEvery { dataSource.fetchChangesSince(USER, null) } returns
                AddonChanges(listOf(remote(updatedAt = "2026-12-16T10:00:05Z", enabled = false, position = 4)))

            sync.pull(USER, null)

            val row = db.addonDao().getById(addonId())!!
            assertFalse(row.enabled)
            assertEquals(4, row.position)
            assertEquals("\"local-etag\"", row.manifestEtag)
            assertEquals(2_000L, row.manifestCheckedAt)
            assertEquals("STATUS", row.lastErrorCode)
            assertEquals(3_000L, row.lastErrorAt)
            assertEquals(4_000L, row.lastOkAt)
        }

    @Test
    fun `pull ignores older and equal rows`() =
        runBlocking {
            db.addonDao().upsert(
                AddonEntity(
                    id = addonId(),
                    url = URL,
                    manifestJson = MANIFEST,
                    enabled = true,
                    addedAt = 1L,
                    position = 0,
                    updatedAtEpochMillis = remoteStampMillis("2026-12-16T10:00:05Z")!!,
                ),
            )
            val equal = remote(updatedAt = "2026-12-16T10:00:05Z", enabled = false)
            val older = remote(updatedAt = "2026-12-16T10:00:04Z", enabled = false)
            coEvery { dataSource.fetchChangesSince(USER, "since") } returns AddonChanges(listOf(equal, older))

            sync.pull(USER, "since")

            assertTrue(db.addonDao().getById(addonId())!!.enabled)
        }

    @Test
    fun `pull ignores rows with bad hash, non-https url or invalid manifest`() =
        runBlocking {
            val badHash = remote(addonId = "0000000000000000")
            val badScheme = remote(url = "http://example.com/manifest.json", addonId = AddonId.fromUrl("http://example.com/manifest.json"))
            val badManifest = remote(manifest = JsonObject(mapOf("id" to JsonPrimitive("x"))))
            val notObject = remote(manifest = null)
            coEvery { dataSource.fetchChangesSince(USER, null) } returns AddonChanges(listOf(badHash, badScheme, badManifest, notObject))

            sync.pull(USER, null)

            assertNull(db.addonDao().getById(addonId()))
            assertNull(db.addonDao().getById(AddonId.fromUrl("http://example.com/manifest.json")))
        }

    @Test
    fun `remote tombstone deletes local row and clears both consents`() =
        runBlocking {
            consent.setConsentSnapshot(addonId(), streamConsent = true, libraryMetaConsent = true, updatedAtMillis = 1_000L)
            db.addonDao().upsert(
                AddonEntity(
                    id = addonId(),
                    url = URL,
                    manifestJson = MANIFEST,
                    enabled = true,
                    addedAt = 1L,
                    position = 0,
                    updatedAtEpochMillis = 1_000L,
                ),
            )
            val tombstone =
                remote(
                    updatedAt = "2026-12-16T10:00:09Z",
                    deletedAt = "2026-12-16T10:00:09Z",
                )
            coEvery { dataSource.fetchChangesSince(USER, null) } returns AddonChanges(listOf(tombstone))

            sync.pull(USER, null)

            assertNull(db.addonDao().getById(addonId()))
            assertFalse(consent.hasConsent(addonId()))
            assertFalse(consent.hasLibraryMetaConsent(addonId()))
            assertEquals(0L, consent.consentUpdatedAt(addonId()))
        }

    @Test
    fun `newer local consent write beats an older remote row`() =
        runBlocking {
            consent.setConsentSnapshot(addonId(), streamConsent = true, libraryMetaConsent = false, updatedAtMillis = 9_000L)
            db.addonDao().upsert(
                AddonEntity(
                    id = addonId(),
                    url = URL,
                    manifestJson = MANIFEST,
                    enabled = true,
                    addedAt = 1L,
                    position = 0,
                    updatedAtEpochMillis = 1_000L,
                ),
            )
            coEvery { dataSource.fetchChangesSince(USER, null) } returns
                AddonChanges(listOf(remote(updatedAt = "1970-01-01T00:00:05Z", streamConsent = false)))

            sync.pull(USER, null)

            assertTrue(consent.hasConsent(addonId()))
            assertTrue(db.addonDao().getById(addonId())!!.enabled)
        }

    @Test
    fun `reconcileLocal enqueues full snapshots for local rows`() =
        runBlocking {
            val outbox =
                AddonOutbox(
                    outboxDao = db.syncOutboxDao(),
                    addonDao = db.addonDao(),
                    consent = consent,
                    currentUserId = { USER },
                    clock = { 500L },
                )
            val reconcileSync = AddonSync(db.addonDao(), consent, dataSource, outbox)
            consent.setConsentSnapshot(addonId(), streamConsent = true, libraryMetaConsent = true, updatedAtMillis = 2_000L)
            db.addonDao().upsert(
                AddonEntity(
                    id = addonId(),
                    url = URL,
                    manifestJson = MANIFEST,
                    enabled = true,
                    addedAt = 100L,
                    position = 1,
                    updatedAtEpochMillis = 100L,
                ),
            )

            val count = reconcileSync.reconcileLocal(USER)

            assertEquals(1, count)
            val rows = db.syncOutboxDao().getPendingItems(USER)
            assertEquals(1, rows.size)
            assertEquals(SyncEntityType.ADDON.name, rows[0].entityType)
            assertEquals(addonId(), rows[0].entityId)
            val payload = JSONObject(rows[0].payloadJson)
            assertEquals(addonId(), payload.getString("addonId"))
            assertEquals(1, payload.getInt("position"))
            assertTrue(payload.getBoolean("streamConsent"))
            assertTrue(payload.getBoolean("libraryMetaConsent"))
            assertNotNull(payload.getJSONObject("manifestJson"))
            assertEquals(isoTimestamp(2_000L), parseAddonPush(rows[0].payloadJson)!!.updatedAt)
        }

    @Test
    fun `configured addon round-trips push and pull preserving url manifest and consents`() =
        runBlocking {
            val configuredUrl = "https://example.com/addons/x/config123/manifest.json"
            val configuredId = AddonId.fromUrl(configuredUrl)
            val configuredManifest =
                """{"id":"org.example.configurable","version":"3.0.0","name":"Configurable","types":["book"],""" +
                    """"catalogs":[],"resources":["catalog"],"behaviorHints":{"configurable":true},""" +
                    """"nexo":{"configure":"https://settings.example.org/configurable-books"}}"""
            consent.setConsentSnapshot(
                configuredId,
                streamConsent = true,
                libraryMetaConsent = true,
                updatedAtMillis = 2_000L,
            )
            db.addonDao().upsert(
                AddonEntity(
                    id = configuredId,
                    url = configuredUrl,
                    manifestJson = configuredManifest,
                    enabled = true,
                    addedAt = 100L,
                    position = 1,
                    updatedAtEpochMillis = 100L,
                ),
            )
            val outbox =
                AddonOutbox(
                    outboxDao = db.syncOutboxDao(),
                    addonDao = db.addonDao(),
                    consent = consent,
                    currentUserId = { USER },
                    clock = { 500L },
                )

            assertTrue(outbox.enqueueCurrent(configuredId))
            val pending = db.syncOutboxDao().getPendingItems(USER).single()
            val push = parseAddonPush(pending.payloadJson)!!
            val pushedManifest = JSONObject(push.manifestJson)
            assertEquals(configuredId, pending.entityId)
            assertEquals(configuredId, push.addonId)
            assertEquals(configuredUrl, push.url)
            assertTrue(pushedManifest.getJSONObject("behaviorHints").getBoolean("configurable"))
            assertEquals(
                "https://settings.example.org/configurable-books",
                pushedManifest.getJSONObject("nexo").getString("configure"),
            )
            assertTrue(AddonSync(db.addonDao(), consent, dataSource, outbox).push(pending, USER))
            coVerify { dataSource.pushAddon(USER, push) }

            val remoteRow =
                RemoteAddonRow(
                    addonId = push.addonId,
                    url = push.url,
                    manifestJson = Json.parseToJsonElement(push.manifestJson) as JsonObject,
                    enabled = false,
                    position = push.position,
                    streamConsent = push.streamConsent,
                    libraryMetaConsent = push.libraryMetaConsent,
                    updatedAt = "2026-12-16T10:00:05Z",
                    deletedAt = null,
                    syncedAt = "2026-12-16T10:00:05Z",
                )
            db.addonDao().delete(configuredId)
            consent.clearConsent(configuredId)
            coEvery { dataSource.fetchChangesSince(USER, null) } returns AddonChanges(listOf(remoteRow))

            AddonSync(db.addonDao(), consent, dataSource).pull(USER, null)

            val restored = db.addonDao().getById(configuredId)!!
            val restoredManifest = JSONObject(restored.manifestJson)
            assertEquals(configuredUrl, restored.url)
            assertFalse(restored.enabled)
            assertTrue(restoredManifest.getJSONObject("behaviorHints").getBoolean("configurable"))
            assertEquals(
                "https://settings.example.org/configurable-books",
                restoredManifest.getJSONObject("nexo").getString("configure"),
            )
            assertTrue(consent.hasConsent(configuredId))
            assertTrue(consent.hasLibraryMetaConsent(configuredId))
            assertNull(db.addonDao().getById(AddonId.fromUrl("https://example.com/addons/x/manifest.json")))

            val older =
                remoteRow.copy(
                    enabled = true,
                    streamConsent = false,
                    libraryMetaConsent = false,
                    updatedAt = "2020-01-01T00:00:00Z",
                )
            coEvery { dataSource.fetchChangesSince(USER, null) } returns AddonChanges(listOf(older))
            AddonSync(db.addonDao(), consent, dataSource).pull(USER, null)

            assertEquals(configuredUrl, db.addonDao().getById(configuredId)!!.url)
            assertFalse(db.addonDao().getById(configuredId)!!.enabled)
            assertTrue(consent.hasConsent(configuredId))
            assertTrue(consent.hasLibraryMetaConsent(configuredId))
        }
}
