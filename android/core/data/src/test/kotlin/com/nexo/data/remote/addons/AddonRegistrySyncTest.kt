package com.nexo.data.remote.addons

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexo.data.local.AppDatabase
import com.nexo.data.local.entity.SyncOperation
import com.nexo.data.remote.supabase.parseAddonPush
import kotlinx.coroutines.runBlocking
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

private const val SYNC_USER = "user-1"
private const val MANIFEST_JSON =
    """{"id":"my-addon","version":"3.0.0","name":"My Addon","types":["book"],""" +
        """"catalogs":[{"type":"book","id":"main","name":"Main catalog"}],""" +
        """"resources":["catalog",{"name":"meta","types":["book"]}]}"""
private const val URL_A = "https://a.example.com/manifest.json"
private const val URL_B = "https://b.example.com/manifest.json"
private const val URL_C = "https://c.example.com/manifest.json"

private class ManifestTransport : AddonHttpTransport {
    override suspend fun fetch(
        url: String,
        ifNoneMatch: String?,
    ): AddonResource = AddonResource(200, "application/json", MANIFEST_JSON.toByteArray(Charsets.UTF_8))
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AddonRegistrySyncTest {
    private lateinit var db: AppDatabase
    private lateinit var consent: InMemoryAddonConsentStore
    private lateinit var registry: AddonRegistry

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        consent = InMemoryAddonConsentStore()
        val outbox =
            AddonOutbox(
                outboxDao = db.syncOutboxDao(),
                addonDao = db.addonDao(),
                consent = consent,
                currentUserId = { SYNC_USER },
            )
        registry =
            AddonRegistry(
                dao = db.addonDao(),
                transport = ManifestTransport(),
                consent = consent,
                syncOutbox = outbox,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun payloadFor(addonId: String) =
        parseAddonPush(
            db
                .syncOutboxDao()
                .getPendingItems(SYNC_USER)
                .first { it.entityId == addonId }
                .payloadJson,
        )

    @Test
    fun `install assigns increasing positions and enqueues full rows`() =
        runBlocking {
            registry.install(URL_A)
            registry.install(URL_B)

            val rows = registry.listInstalled()
            assertEquals(listOf(AddonId.fromUrl(URL_A), AddonId.fromUrl(URL_B)), rows.map { it.id })
            assertEquals(listOf(0, 1), rows.map { it.position })
            val outboxRows = db.syncOutboxDao().getPendingItems(SYNC_USER)
            assertEquals(2, outboxRows.size)
            assertTrue(outboxRows.all { it.entityType == "ADDON" && it.operation == SyncOperation.UPDATE.name })
            val payload = payloadFor(AddonId.fromUrl(URL_A))!!
            assertEquals(0, payload.position)
            assertNotNull(payload.manifestJson)
            assertFalse(payload.streamConsent)
        }

    @Test
    fun `move reorders, bumps both stamps, and bounds are no-ops`() =
        runBlocking {
            registry.install(URL_A)
            registry.install(URL_B)
            registry.install(URL_C)
            val idA = AddonId.fromUrl(URL_A)
            val idB = AddonId.fromUrl(URL_B)
            val idC = AddonId.fromUrl(URL_C)
            val stampB = db.addonDao().getById(idB)!!.updatedAtEpochMillis
            val stampC = db.addonDao().getById(idC)!!.updatedAtEpochMillis

            registry.move(idB, AddonMoveDirection.UP)

            assertEquals(listOf(idB, idA, idC), registry.listInstalled().map { it.id })
            assertEquals(listOf(0, 1, 2), db.addonDao().getAll().map { it.position })
            assertTrue(db.addonDao().getById(idB)!!.updatedAtEpochMillis > stampB)
            assertEquals(0, payloadFor(idB)!!.position)

            val beforeNoOp = registry.listInstalled().map { it.id to it.position }
            val stampA = db.addonDao().getById(idA)!!.updatedAtEpochMillis
            registry.move(idB, AddonMoveDirection.UP)
            registry.move(idC, AddonMoveDirection.DOWN)
            assertEquals(beforeNoOp, registry.listInstalled().map { it.id to it.position })
            assertEquals(stampA, db.addonDao().getById(idA)!!.updatedAtEpochMillis)
            assertEquals(stampC, db.addonDao().getById(idC)!!.updatedAtEpochMillis)
        }

    @Test
    fun `enable and consent mutations update stamp and enqueue full snapshot`() =
        runBlocking {
            val id = AddonId.fromUrl(URL_A)
            registry.install(URL_A)
            val installStamp = db.addonDao().getById(id)!!.updatedAtEpochMillis
            db.syncOutboxDao().deleteById(
                db
                    .syncOutboxDao()
                    .getPendingItems(SYNC_USER)
                    .single()
                    .id,
                SYNC_USER,
            )

            registry.setEnabled(id, false)
            val disabled = payloadFor(id)!!
            assertFalse(disabled.enabled)
            assertTrue(db.addonDao().getById(id)!!.updatedAtEpochMillis > installStamp)

            registry.recordAddonConsent(id)
            registry.setLibraryMetaConsent(id, true)
            registry.awaitPendingSync()

            val payload = payloadFor(id)!!
            assertTrue(payload.streamConsent)
            assertTrue(payload.libraryMetaConsent)
            assertFalse(payload.enabled)
            assertTrue(db.addonDao().getById(id)!!.updatedAtEpochMillis > installStamp)

            registry.revokeAddonConsent(id)
            registry.setLibraryMetaConsent(id, false)
            registry.awaitPendingSync()

            val revoked = payloadFor(id)!!
            assertFalse(revoked.streamConsent)
            assertFalse(revoked.libraryMetaConsent)
        }

    @Test
    fun `uninstall deletes local row, clears consents and enqueues idempotent tombstone`() =
        runBlocking {
            val id = AddonId.fromUrl(URL_A)
            registry.install(URL_A)
            registry.recordAddonConsent(id)
            registry.setLibraryMetaConsent(id, true)
            registry.awaitPendingSync()

            registry.uninstall(id)

            assertNull(db.addonDao().getById(id))
            assertFalse(consent.hasConsent(id))
            assertFalse(consent.hasLibraryMetaConsent(id))
            val outboxRow = db.syncOutboxDao().getPendingItems(SYNC_USER).single()
            assertEquals(SyncOperation.DELETE.name, outboxRow.operation)
            val tombstone = parseAddonPush(outboxRow.payloadJson)!!
            assertNotNull(tombstone.deletedAt)
            assertEquals(tombstone.updatedAt, tombstone.deletedAt)
            assertTrue(tombstone.streamConsent)
            assertTrue(tombstone.libraryMetaConsent)
            assertEquals(URL_A, tombstone.url)

            registry.uninstall(id)

            assertEquals(1, db.syncOutboxDao().getPendingItems(SYNC_USER).size)
            assertEquals(
                outboxRow.payloadJson,
                db
                    .syncOutboxDao()
                    .getPendingItems(SYNC_USER)
                    .single()
                    .payloadJson,
            )
        }
}
