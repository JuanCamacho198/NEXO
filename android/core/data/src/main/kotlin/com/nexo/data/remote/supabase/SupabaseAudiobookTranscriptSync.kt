package com.nexo.data.remote.supabase

import io.github.jan.supabase.annotations.SupabaseExperimental
import io.github.jan.supabase.postgrest.postgrest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.time.Instant

/** Canonical camelCase transcript payload exchanged with Desktop (fixture contract). */
@Serializable
data class AudiobookTranscript(
    val userId: String,
    val bookId: String,
    val trackIndex: Int,
    val vttContent: String,
    val engine: String,
    val modelId: String,
    val language: String? = null,
    val updatedAt: String,
)

/** snake_case row shape stored in `public.audiobook_transcripts`. */
@Serializable
data class SupabaseAudiobookTranscriptRow(
    @SerialName("user_id") val userId: String,
    @SerialName("book_id") val bookId: String,
    @SerialName("track_index") val trackIndex: Int,
    @SerialName("vtt_content") val vttContent: String,
    val engine: String,
    @SerialName("model_id") val modelId: String,
    val language: String? = null,
    @SerialName("updated_at") val updatedAt: String,
) {
    fun toTranscript(): AudiobookTranscript =
        AudiobookTranscript(
            userId = userId,
            bookId = bookId,
            trackIndex = trackIndex,
            vttContent = vttContent,
            engine = engine,
            modelId = modelId,
            language = language,
            updatedAt = updatedAt,
        )

    companion object {
        fun from(transcript: AudiobookTranscript): SupabaseAudiobookTranscriptRow =
            SupabaseAudiobookTranscriptRow(
                userId = transcript.userId,
                bookId = transcript.bookId,
                trackIndex = transcript.trackIndex,
                vttContent = transcript.vttContent,
                engine = transcript.engine,
                modelId = transcript.modelId,
                language = transcript.language,
                updatedAt = transcript.updatedAt,
            )
    }
}

fun parseTranscriptTimestamp(raw: String?): Instant? =
    raw?.trim()?.takeIf { it.isNotEmpty() }?.let { value ->
        runCatching { Instant.parse(value) }.getOrNull()
    }

/**
 * LWW transcript merge: a strictly newer remote timestamp wins, while equal or
 * unparseable timestamps keep local (fixture contract).
 */
fun resolveAudiobookTranscript(
    local: AudiobookTranscript?,
    remote: AudiobookTranscript?,
): AudiobookTranscript? {
    if (remote == null) return local
    if (local == null) return remote
    val remoteInstant = parseTranscriptTimestamp(remote.updatedAt) ?: return local
    val localInstant = parseTranscriptTimestamp(local.updatedAt) ?: Instant.MIN
    return if (remoteInstant.isAfter(localInstant)) remote else local
}

fun transcriptSidecarFile(audioFile: File): File = File(audioFile.parentFile, "${audioFile.nameWithoutExtension}.vtt")

interface AudiobookTranscriptRemoteSource {
    suspend fun fetch(
        userId: String,
        bookId: String,
        trackIndex: Int,
    ): AudiobookTranscript?

    suspend fun upsert(transcript: AudiobookTranscript): Boolean
}

@OptIn(SupabaseExperimental::class)
class SupabaseAudiobookTranscriptRemoteSource : AudiobookTranscriptRemoteSource {
    private val postgrest get() = SupabaseClientProvider.client.postgrest

    override suspend fun fetch(
        userId: String,
        bookId: String,
        trackIndex: Int,
    ): AudiobookTranscript? =
        runCatching {
            postgrest["audiobook_transcripts"]
                .select {
                    filter {
                        eq("user_id", userId)
                        eq("book_id", bookId)
                        eq("track_index", trackIndex)
                    }
                }.decodeSingleOrNullTolerant<SupabaseAudiobookTranscriptRow>()
                ?.toTranscript()
        }.getOrNull()

    override suspend fun upsert(transcript: AudiobookTranscript): Boolean =
        runCatching {
            postgrest["audiobook_transcripts"]
                .upsert(SupabaseAudiobookTranscriptRow.from(transcript)) {
                    onConflict = "user_id, book_id, track_index"
                    headers.append("Prefer", "return=minimal")
                }
            true
        }.getOrDefault(false)
}

/**
 * Pull/push sync for chapter `.vtt` sidecars against `audiobook_transcripts`.
 * Remote rows strictly newer than the local sidecar overwrite it so Desktop
 * transcripts appear on Android without any local runtime.
 */
class SupabaseAudiobookTranscriptSync(
    private val remote: AudiobookTranscriptRemoteSource,
    private val currentUserId: suspend () -> String?,
    private val nowIso: () -> String = { Instant.now().toString() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun pullForChapter(
        bookId: String,
        trackIndex: Int,
        audioFile: File,
        language: String? = null,
    ): String? {
        val sidecar = transcriptSidecarFile(audioFile)
        val userId = currentUserId()
        val local = readLocalTranscript(sidecar, userId.orEmpty(), bookId, trackIndex, language)
        val remoteRow = userId?.let { id -> runCatching { remote.fetch(id, bookId, trackIndex) }.getOrNull() }
        val winner = resolveAudiobookTranscript(local, remoteRow)
        if (winner != null && winner === remoteRow) {
            withContext(ioDispatcher) {
                sidecar.parentFile?.mkdirs()
                sidecar.writeText(winner.vttContent)
            }
            return winner.vttContent
        }
        if (winner != null && winner === local && userId != null && (remoteRow == null || winner !== remoteRow)) {
            runCatching { remote.upsert(local.copy(userId = userId)) }
        }
        return winner?.vttContent
    }

    suspend fun pushForChapter(
        bookId: String,
        trackIndex: Int,
        audioFile: File,
        engine: String,
        modelId: String,
        language: String?,
        vttContent: String,
    ): Boolean {
        val sidecar = transcriptSidecarFile(audioFile)
        withContext(ioDispatcher) {
            sidecar.parentFile?.mkdirs()
            sidecar.writeText(vttContent)
        }
        val userId = currentUserId() ?: return false
        val transcript =
            AudiobookTranscript(
                userId = userId,
                bookId = bookId,
                trackIndex = trackIndex,
                vttContent = vttContent,
                engine = engine,
                modelId = modelId,
                language = language,
                updatedAt = nowIso(),
            )
        return runCatching { remote.upsert(transcript) }.getOrDefault(false)
    }

    private suspend fun readLocalTranscript(
        sidecar: File,
        userId: String,
        bookId: String,
        trackIndex: Int,
        language: String?,
    ): AudiobookTranscript? {
        val content =
            withContext(ioDispatcher) {
                if (sidecar.isFile) runCatching { sidecar.readText() }.getOrNull() else null
            }?.takeIf { it.isNotBlank() } ?: return null
        return AudiobookTranscript(
            userId = userId,
            bookId = bookId,
            trackIndex = trackIndex,
            vttContent = content,
            engine = "local",
            modelId = "sidecar",
            language = language,
            updatedAt = Instant.ofEpochMilli(sidecar.lastModified()).toString(),
        )
    }
}
