package com.nexo.data.remote.sync

import com.google.api.client.http.AbstractInputStreamContent
import com.google.api.client.http.HttpHeaders
import com.google.api.client.http.HttpResponseException
import com.google.api.services.drive.Drive
import com.google.api.services.drive.model.File
import com.google.api.services.drive.model.FileList
import com.nexo.debug.DebugLog
import com.nexo.domain.error.AppError
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.OutputStream
import java.net.UnknownHostException

/** Unit tests for [GoogleDriveStorageRemoteDataSource] (D1 desktop protocol). */
class GoogleDriveStorageRemoteDataSourceTest {
    private lateinit var files: Drive.Files
    private val listResults = mutableListOf<FileList>()
    private var downloadBytes: ByteArray = byteArrayOf()

    @Before fun setUp() {
        files = mockk()
        listResults.clear()
        downloadBytes = byteArrayOf()
        GoogleDriveStorageRemoteDataSource.__resetGDriveFolderCache()
        DebugLog.clear()
    }

    @After fun tearDown() = unmockkAll()

    private fun source(tokenRefresher: (suspend () -> Result<String>)? = null): GoogleDriveStorageRemoteDataSource {
        val drive = mockk<Drive>()
        val list = mockk<Drive.Files.List>()
        every { list.setQ(any()) } returns list
        every { list.setSpaces(any()) } returns list
        every { list.setFields(any()) } returns list
        every { list.execute() } answers { listResults.removeAt(0) }
        every { files.list() } returns list
        val folder = mockk<Drive.Files.Create>()
        val folderIds = ArrayDeque(listOf("next", "books"))
        every { folder.setFields(any()) } returns folder
        every { folder.execute() } answers { File().setId(folderIds.removeFirst()) }
        every { files.create(any<File>()) } returns folder
        val file = mockk<Drive.Files.Create>()
        every { file.setFields(any()) } returns file
        every { file.execute() } answers { File().setId("f1") }
        every { files.create(any<File>(), any<AbstractInputStreamContent>()) } returns file
        val get = mockk<Drive.Files.Get>()
        every { get.executeMediaAndDownloadTo(any()) } answers {
            firstArg<OutputStream>().write(downloadBytes)
        }
        every { files.get(any()) } returns get
        every { drive.files() } returns files
        return GoogleDriveStorageRemoteDataSource(drive, tokenRefresher = tokenRefresher)
    }

    private fun id(id: String) = FileList().apply { files = listOf(File().setId(id)) }

    private fun empty() = FileList().apply { files = emptyList() }

    @Test fun upload_createsFolderAndFileByName() =
        runBlocking {
            repeat(4) { listResults.add(empty()) }
            source().upload("books/u1/b.pdf", "c".toByteArray())
            verify(exactly = 2) { files.create(any<File>()) }
            verify { files.create(match { it.name == "b.pdf" }, any<AbstractInputStreamContent>()) }
        }

    @Test fun download_byName_returnsBytes() =
        runBlocking {
            listResults.add(id("next"))
            listResults.add(id("books"))
            listResults.add(FileList().apply { files = listOf(File().setId("f1").setName("b.pdf")) })
            downloadBytes = "hi".toByteArray()
            assertEquals("hi", String(source().download("books/u1/b.pdf")))
        }

    @Test fun download_fallsBackToReadableNameWhenCanonicalNameIsAbsent() =
        runBlocking {
            val uuid = "5b4ba1c1-1b6f-4301-816a-40385be603fa"
            listResults.add(id("next"))
            listResults.add(id("books"))
            // Exact canonical-name search misses: the file is stored readable.
            listResults.add(empty())
            // Fallback `name contains '<id>.'` finds it under the readable name.
            listResults.add(
                FileList().apply {
                    files = listOf(File().setId("f1").setName("Prisioneros de la geografía -- $uuid.epub"))
                },
            )
            downloadBytes = "hi".toByteArray()
            assertEquals("hi", String(source().download("books/u1/$uuid.epub")))
            verify { files.get("f1") }
        }

    @Test fun download_readableFallbackIgnoresNameThatOnlySharesTheIdPrefix() =
        runBlocking {
            val uuid = "5b4ba1c1-1b6f-4301-816a-40385be603fa"
            listResults.add(id("next"))
            listResults.add(id("books"))
            listResults.add(empty())
            // A sibling whose readable name embeds a LONGER id: it must not be
            // mistaken for this book (the suffix must match exactly).
            listResults.add(
                FileList().apply {
                    files = listOf(File().setId("other").setName("Otro -- ${uuid}extra.epub"))
                },
            )
            val outcome = runCatching { source().download("books/u1/$uuid.epub") }
            if (outcome.isSuccess) {
                throw AssertionError("must not resolve a longer-id sibling")
            }
        }

    @Test fun list_mapsNamesToLogicalPaths() =
        runBlocking {
            listResults.add(id("next"))
            listResults.add(id("books"))
            listResults.add(FileList().apply { files = listOf(File().setName("a.epub"), File().setName("b.pdf")) })
            assertEquals(listOf("books/u1/a.epub", "books/u1/b.pdf"), source().list("books/u1/"))
        }

    @Test fun secondUpload_reusesResolvedFolder_noDuplicateFolders() =
        runBlocking {
            // First upload: find Nexo (empty) → create; find Books (empty) → create; find file (empty) → upload.
            // Second upload (cache hit): find file (empty) → upload — NO folder creations.
            repeat(5) { listResults.add(empty()) }
            val src = source()
            src.upload("books/u1/a.epub", "a".toByteArray())
            src.upload("books/u1/b.epub", "b".toByteArray())
            // Exactly TWO folder creates total (one Nexo + one Books), never four.
            verify(exactly = 2) { files.create(any<File>()) }
            verify(exactly = 2) { files.create(match { it.name == "a.epub" || it.name == "b.epub" }, any<AbstractInputStreamContent>()) }
        }

    private suspend fun uploadFailure(cause: Throwable): AppError {
        repeat(4) { listResults.add(empty()) }
        val source = source()
        val failing = mockk<Drive.Files.Create>()
        every { failing.setFields(any()) } returns failing
        every { failing.execute() } throws cause
        every { files.create(any<File>(), any<AbstractInputStreamContent>()) } returns failing
        try {
            source.upload("books/u1/b.pdf", "c".toByteArray())
        } catch (error: AppError) {
            return error
        }
        throw AssertionError("upload should have failed")
    }

    @Test fun upload_offline_keepsTheNetworkCauseSoTheOutboxDoesNotCountIt() =
        runBlocking {
            val error = uploadFailure(UnknownHostException("www.googleapis.com"))
            assertEquals(SyncFailureKind.Transient, classifySyncFailure(error))
        }

    @Test fun upload_serverError_isTransient_andBadRequest_isRejected() =
        runBlocking {
            val unavailable = uploadFailure(HttpResponseException.Builder(503, null, HttpHeaders()).build())
            assertEquals(SyncFailureKind.Transient, classifySyncFailure(unavailable))
            GoogleDriveStorageRemoteDataSource.__resetGDriveFolderCache()
            listResults.clear()
            val badRequest = uploadFailure(HttpResponseException.Builder(400, null, HttpHeaders()).build())
            assertEquals(SyncFailureKind.Rejected, classifySyncFailure(badRequest))
        }

    private fun failFirstUploadWith401(
        source: GoogleDriveStorageRemoteDataSource,
        secondAttemptFails: Boolean,
    ) {
        val unauthorized = HttpResponseException.Builder(401, null, HttpHeaders()).build()
        val create = mockk<Drive.Files.Create>()
        every { create.setFields(any()) } returns create
        var calls = 0
        every { create.execute() } answers {
            calls++
            if (calls == 1 || secondAttemptFails) throw unauthorized else File().setId("f1")
        }
        every { files.create(any<File>(), any<AbstractInputStreamContent>()) } returns create
    }

    @Test fun recoveredUnauthorized_doesNotRaiseAnErrorEvent() =
        runBlocking {
            repeat(8) { listResults.add(empty()) }
            val source = source(tokenRefresher = { Result.success("fresh") })
            failFirstUploadWith401(source, secondAttemptFails = false)

            source.upload("books/u1/b.pdf", "c".toByteArray())

            assertTrue(DebugLog.errorEvents.value.isEmpty())
        }

    @Test fun unauthorizedAgainAfterRefresh_raisesOneErrorEvent() =
        runBlocking {
            repeat(8) { listResults.add(empty()) }
            val source = source(tokenRefresher = { Result.success("fresh") })
            failFirstUploadWith401(source, secondAttemptFails = true)

            try {
                source.upload("books/u1/b.pdf", "c".toByteArray())
            } catch (_: AppError) {
            }

            assertEquals(1, DebugLog.errorEvents.value.size)
        }
}
