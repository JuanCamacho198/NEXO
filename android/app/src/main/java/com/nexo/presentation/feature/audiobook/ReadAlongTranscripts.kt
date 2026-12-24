package com.nexo.presentation.feature.audiobook

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nexo.data.audiobook.AudiobookCue
import com.nexo.data.audiobook.AudiobookCueParser
import com.nexo.data.audiobook.AudiobookTranscriptionEngine
import com.nexo.data.audiobook.TranscriptionRuntimeUnavailableException
import com.nexo.data.remote.supabase.SupabaseAudiobookTranscriptSync
import com.nexo.domain.model.AudiobookTrack
import com.nexo.presentation.util.getContentDisplayName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal data class LoadedTranscript(
    val name: String,
    val cues: List<AudiobookCue>,
)

/**
 * Holds read-along transcripts for the current audiobook: sidecar `.vtt` /
 * `.txt` / `.json` files next to each local chapter, remote Supabase `.vtt`
 * sync, and user-picked or locally generated files.
 */
@Stable
internal class ReadAlongTranscriptStore(
    private val context: Context,
    private val scope: CoroutineScope,
    private val bookId: String,
    private val transcriptSync: SupabaseAudiobookTranscriptSync?,
) {
    private var selected by mutableStateOf<Map<String, LoadedTranscript>>(emptyMap())
    private var sidecars by mutableStateOf<Map<String, LoadedTranscript>>(emptyMap())
    private val attemptedSidecars = mutableSetOf<String>()

    var syncing by mutableStateOf(false)
        private set

    var statusMessage by mutableStateOf<String?>(null)

    fun transcriptFor(track: AudiobookTrack?): LoadedTranscript? = track?.let { selected[it.id] ?: sidecars[it.id] }

    suspend fun ensureSidecar(track: AudiobookTrack?) {
        val current = track ?: return
        if (current.id in attemptedSidecars) return
        attemptedSidecars += current.id
        val localPath = current.localPath
        if (localPath.isNullOrBlank()) return
        val chapterFile = File(localPath)
        val localLoaded = withContext(Dispatchers.IO) { loadSidecarTranscript(chapterFile, current.durationMs) }
        if (localLoaded != null) {
            sidecars = sidecars + (current.id to localLoaded)
        }
        val sync = transcriptSync ?: return
        syncing = true
        try {
            val remoteContent = sync.pullForChapter(bookId, current.trackIndex, chapterFile, language = null)
            if (!remoteContent.isNullOrBlank()) {
                val cues =
                    AudiobookCueParser.parseVtt(remoteContent).ifEmpty {
                        AudiobookCueParser.parseAuto(remoteContent, "${chapterFile.nameWithoutExtension}.vtt", current.durationMs)
                    }
                if (cues.isNotEmpty()) {
                    sidecars = sidecars + (current.id to LoadedTranscript("${chapterFile.nameWithoutExtension}.vtt", cues))
                }
            }
        } catch (_: Throwable) {
            // Offline is expected: keep the local sidecar/transcript.
        } finally {
            syncing = false
        }
    }

    fun applyPickedTranscript(
        uri: Uri?,
        track: AudiobookTrack?,
    ) {
        val current = track ?: return
        val picked = uri ?: return
        statusMessage = null
        scope.launch {
            val loaded =
                withContext(Dispatchers.IO) {
                    val name = getContentDisplayName(context, picked) ?: picked.lastPathSegment ?: "transcript"
                    val text =
                        context.contentResolver
                            .openInputStream(picked)
                            ?.bufferedReader()
                            ?.use { it.readText() }
                            ?: return@withContext null
                    val cues = AudiobookCueParser.parseAuto(text, name, current.durationMs)
                    cues.takeIf { it.isNotEmpty() }?.let { LoadedTranscript(name, it) }
                }
            if (loaded != null) {
                selected = selected + (current.id to loaded)
                pushTranscript(current, AudiobookCueParser.toVtt(loaded.cues), engine = "manual", modelId = "manual", language = null)
            }
        }
    }

    suspend fun generateTranscript(
        track: AudiobookTrack,
        engine: AudiobookTranscriptionEngine,
        modelDir: File,
        language: String?,
    ) {
        statusMessage = null
        val localPath = track.localPath
        if (localPath.isNullOrBlank()) {
            statusMessage = TranscriptionRuntimeUnavailableException(engine.engineId).message
            return
        }
        if (!engine.isAvailable()) {
            statusMessage = TranscriptionRuntimeUnavailableException(engine.engineId).message
            return
        }
        val result =
            withContext(Dispatchers.IO) {
                engine.transcribeChapter(File(localPath), modelDir, language)
            }
        result.fold(
            onSuccess = { vttContent ->
                val cues = AudiobookCueParser.parseVtt(vttContent)
                if (cues.isEmpty()) {
                    statusMessage = "RuntimeUnavailable: engine returned no transcript cues"
                } else {
                    val name = "${File(localPath).nameWithoutExtension}.vtt"
                    selected = selected + (track.id to LoadedTranscript(name, cues))
                    pushTranscript(track, vttContent, engine.engineId, "local", language)
                }
            },
            onFailure = { error ->
                statusMessage = error.message ?: TranscriptionRuntimeUnavailableException(engine.engineId).message
            },
        )
    }

    private suspend fun pushTranscript(
        track: AudiobookTrack,
        vttContent: String,
        engine: String,
        modelId: String,
        language: String?,
    ) {
        val localPath = track.localPath
        if (localPath.isNullOrBlank()) return
        val sync = transcriptSync ?: return
        runCatching {
            sync.pushForChapter(
                bookId = bookId,
                trackIndex = track.trackIndex,
                audioFile = File(localPath),
                engine = engine,
                modelId = modelId,
                language = language,
                vttContent = vttContent,
            )
        }
    }
}

internal fun loadSidecarTranscript(
    chapterFile: File,
    durationMs: Long,
): LoadedTranscript? {
    val parent = chapterFile.parentFile ?: return null
    val baseName = chapterFile.nameWithoutExtension
    val candidates =
        listOf(
            File(parent, "$baseName.vtt"),
            File(parent, "$baseName.json"),
            File(parent, "$baseName.txt"),
        )
    val sidecar = candidates.firstOrNull { it.exists() && it.isFile } ?: return null
    val text = runCatching { sidecar.readText() }.getOrNull() ?: return null
    val cues = AudiobookCueParser.parseAuto(text, sidecar.name, durationMs)
    return cues.takeIf { it.isNotEmpty() }?.let { LoadedTranscript(sidecar.name, it) }
}
