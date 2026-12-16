package com.nexo.data.local.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexo.data.local.AppDatabase
import com.nexo.data.local.DictionaryNormalizer
import com.nexo.data.local.entity.DefinitionCacheEntity
import com.nexo.data.local.entity.TranslationCacheEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LookupCacheDaoTest {
    private lateinit var db: AppDatabase
    private lateinit var definitions: DefinitionCacheDao
    private lateinit var translations: TranslationCacheDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        definitions = db.definitionCacheDao()
        translations = db.translationCacheDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun definition(
        key: String,
        createdAt: Long,
        userId: String = "user-a",
    ) = DefinitionCacheEntity(
        key = key,
        userId = userId,
        word = key,
        wordNormalized = key,
        wordLanguage = "en",
        readerLanguage = "es",
        payload = "{}",
        createdAtEpochMillis = createdAt,
    )

    private fun translation(
        id: String,
        original: String,
        createdAt: Long,
        userId: String = "user-a",
    ) = TranslationCacheEntity(
        id = id,
        userId = userId,
        originalText = original,
        wordNormalized = DictionaryNormalizer.normalize(original),
        langPair = "es|en",
        translatedText = "t-$original",
        createdAtEpochMillis = createdAt,
    )

    @Test
    fun `a definition put reads back for its owner only`() =
        runBlocking {
            definitions.put(definition("house", createdAt = 5))

            val row = definitions.get("user-a", "house")
            assertNotNull(row)
            assertEquals("a new row starts as used when written", 5L, row?.lastUsedAtEpochMillis)
            assertNull(definitions.get("user-b", "house"))
        }

    @Test
    fun `a translation is found under case and accent variants of the phrase`() =
        runBlocking {
            translations.put(translation("1", "Francés", createdAt = 1))

            val hit = translations.get("user-a", "es|en", DictionaryNormalizer.normalize("  francés "))
            assertEquals("t-Francés", hit?.translatedText)
            assertEquals(hit, translations.get("user-a", "es|en", DictionaryNormalizer.normalize("FRANCES")))
            assertNull(translations.get("user-a", "en|es", DictionaryNormalizer.normalize("francés")))
        }

    @Test
    fun `the definition cap keeps the most recently used rows`() =
        runBlocking {
            definitions.put(definition("a", createdAt = 1))
            definitions.put(definition("b", createdAt = 2))
            definitions.put(definition("c", createdAt = 3))
            definitions.touch("user-a", "a", nowMillis = 10)

            val removed = definitions.deleteOldestBeyond("user-a", keep = 2)

            assertEquals(1, removed)
            assertNotNull("the oldest row was used last, so it stays", definitions.get("user-a", "a"))
            assertNull("the least recently used row goes", definitions.get("user-a", "b"))
            assertNotNull(definitions.get("user-a", "c"))
        }

    @Test
    fun `the translation cap keeps the most recently used rows and never another account's`() =
        runBlocking {
            translations.put(translation("1", "uno", createdAt = 1))
            translations.put(translation("2", "dos", createdAt = 2))
            translations.put(translation("3", "tres", createdAt = 3))
            translations.put(translation("9", "nueve", createdAt = 0, userId = "user-b"))
            translations.touch("user-a", "1", nowMillis = 10)

            val removed = translations.deleteOldestBeyond("user-a", keep = 2)

            assertEquals(1, removed)
            assertEquals(2, translations.count("user-a"))
            assertNotNull(translations.get("user-a", "es|en", "uno"))
            assertNull(translations.get("user-a", "es|en", "dos"))
            assertEquals(1, translations.count("user-b"))
        }
}
