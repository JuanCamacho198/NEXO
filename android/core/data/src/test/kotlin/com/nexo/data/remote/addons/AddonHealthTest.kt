package com.nexo.data.remote.addons

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexo.data.local.AppDatabase
import com.nexo.data.local.entity.AddonEntity
import com.nexo.data.remote.addons.protocol.AddonClient
import com.nexo.data.remote.catalog.addonSource
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val HEALTH_ADDON_A = "aaaa000000000001"
private const val HEALTH_ADDON_B = "bbbb000000000002"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AddonHealthTest {
    private lateinit var db: AppDatabase
    private var clock = 1_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        clock = 1_000L
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun row(
        id: String,
        manifest: String = "{}",
    ) = AddonEntity(
        id = id,
        url = "https://$id.example/manifest.json",
        manifestJson = manifest,
        enabled = true,
        addedAt = 1L,
    )

    private fun provider(
        rows: List<InstalledAddonRow>,
        transport: AddonHttpTransport,
        health: AddonHealthRecorder,
        consent: AddonConsentStore = InMemoryAddonConsentStore(),
    ) = AddonCatalogProvider(
        rows,
        AddonClient(AddonProtocolTransport(transport)),
        consent,
        { false },
        health,
    )

    private fun AddonEntity.toInstalledHealth(): AddonHealth =
        InstalledAddonRow(
            id = id,
            url = url,
            manifest = v3Manifest("health-check", "Health"),
            enabled = enabled,
            addedAt = addedAt,
            lastErrorCode = lastErrorCode,
            lastErrorAt = lastErrorAt,
            lastOkAt = lastOkAt,
        ).health

    private fun book(id: String = "gutenberg:1342"): CatalogBook =
        CatalogBook(
            id = id,
            provider = addonSource(HEALTH_ADDON_A),
            title = "Pride and Prejudice",
            authors = listOf("Jane Austen"),
            coverUrl = null,
            languages = emptyList(),
            subjects = emptyList(),
            downloadUrl = null,
        )

    @Test
    fun `health store persists only transitions and keeps the first timestamp of steady state`() =
        runTest {
            val id = HEALTH_ADDON_A
            db.addonDao().upsert(row(id))
            val store = AddonHealthStore(db.addonDao(), now = { clock })

            store.recordFailure(id, AddonHealthCodes.REQUEST_STATUS)
            var stored = db.addonDao().getById(id)!!
            assertEquals(AddonHealthCodes.REQUEST_STATUS, stored.lastErrorCode)
            assertEquals(1_000L, stored.lastErrorAt)

            clock = 2_000L
            store.recordFailure(id, AddonHealthCodes.REQUEST_STATUS)
            stored = db.addonDao().getById(id)!!
            assertEquals(1_000L, stored.lastErrorAt)

            clock = 3_000L
            store.recordFailure(id, AddonHealthCodes.REQUEST_TIMEOUT)
            stored = db.addonDao().getById(id)!!
            assertEquals(AddonHealthCodes.REQUEST_TIMEOUT, stored.lastErrorCode)
            assertEquals(3_000L, stored.lastErrorAt)

            clock = 4_000L
            store.recordSuccess(id)
            stored = db.addonDao().getById(id)!!
            assertEquals(AddonHealthCodes.REQUEST_TIMEOUT, stored.lastErrorCode)
            assertEquals(3_000L, stored.lastErrorAt)
            assertEquals(4_000L, stored.lastOkAt)

            clock = 5_000L
            store.recordSuccess(id)
            stored = db.addonDao().getById(id)!!
            assertEquals(4_000L, stored.lastOkAt)
        }

    @Test
    fun `search outcomes mark the addon active on success and error on failure`() =
        runTest {
            val id = HEALTH_ADDON_A
            db.addonDao().upsert(row(id))
            val health = AddonHealthStore(db.addonDao(), now = { clock })
            val addon = addonRow(id, "A")
            val successTransport =
                FanoutTransport(
                    mapOf(
                        "https://$id.example/catalog/book/main/search=dune.json" to
                            catalogEnvelope("gutenberg:1342" to "Pride and Prejudice"),
                    ),
                )

            val page = provider(listOf(addon), successTransport, health).search("dune", 1)

            assertEquals(1, page.results.size)
            var stored = db.addonDao().getById(id)!!
            assertNull(stored.lastErrorCode)
            assertEquals(1_000L, stored.lastOkAt)
            assertEquals(AddonHealth.OK, stored.toInstalledHealth())

            clock = 2_000L
            val failingTransport =
                FanoutTransport(
                    statuses = mapOf("https://$id.example/catalog/book/main/search=dune.json" to 500),
                )
            assertTrue(provider(listOf(addon), failingTransport, health).search("dune", 1).results.isEmpty())
            stored = db.addonDao().getById(id)!!
            assertEquals(AddonHealthCodes.REQUEST_STATUS, stored.lastErrorCode)
            assertEquals(2_000L, stored.lastErrorAt)
            assertEquals(AddonHealth.ERROR, stored.toInstalledHealth())

            clock = 3_000L
            val metaTransport =
                FanoutTransport(
                    mapOf(
                        "https://$id.example/meta/book/gutenberg:1342.json" to
                            metaEnvelope("gutenberg:1342", "Pride and Prejudice"),
                    ),
                )
            assertEquals(
                "Pride and Prejudice",
                provider(listOf(addon), metaTransport, health).getDetails("gutenberg:1342").title,
            )
            stored = db.addonDao().getById(id)!!
            assertEquals(AddonHealthCodes.REQUEST_STATUS, stored.lastErrorCode)
            assertEquals(3_000L, stored.lastOkAt)
            assertEquals(AddonHealth.OK, stored.toInstalledHealth())
        }

    @Test
    fun `meta and resolve failures record health errors`() =
        runTest {
            val id = HEALTH_ADDON_A
            db.addonDao().upsert(row(id))
            val health = AddonHealthStore(db.addonDao(), now = { clock })
            val addon = addonRow(id, "A")
            val consent = InMemoryAddonConsentStore().apply { recordConsent(id) }

            val failing =
                FanoutTransport(
                    statuses =
                        mapOf(
                            "https://$id.example/meta/book/gutenberg:1342.json" to 500,
                            "https://$id.example/stream/book/gutenberg:1342.json" to 500,
                        ),
                )
            val subject = provider(listOf(addon), failing, health, consent)

            try {
                subject.getDetails("gutenberg:1342")
                fail("expected NOT_FOUND")
            } catch (err: CatalogException) {
                assertEquals(CatalogErrorCode.NOT_FOUND, err.code)
            }
            var stored = db.addonDao().getById(id)!!
            assertEquals(AddonHealthCodes.REQUEST_STATUS, stored.lastErrorCode)
            assertEquals(1_000L, stored.lastErrorAt)

            clock = 2_000L
            val failure = runCatching { subject.resolveAccess(book()) }.exceptionOrNull()
            assertEquals(CatalogErrorCode.UPSTREAM_ERROR, (failure as CatalogException).code)
            stored = db.addonDao().getById(id)!!
            assertEquals(AddonHealthCodes.REQUEST_STATUS, stored.lastErrorCode)
        }
}
