package com.nexo.presentation.feature.audiobook

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nexo.data.audiobook.AudiobookCue
import com.nexo.data.audiobook.AudiobookCueParser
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
 * `.txt` / `.json` files next to each local chapter, plus user-picked files.
 */
@Stable
internal class ReadAlongTranscriptStore(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private var selected by mutableStateOf<Map<String, LoadedTranscript>>(emptyMap())
    private var sidecars by mutableStateOf<Map<String, LoadedTranscript>>(emptyMap())
    private val attemptedSidecars = mutableSetOf<String>()

    fun transcriptFor(track: AudiobookTrack?): LoadedTranscript? = track?.let { selected[it.id] ?: sidecars[it.id] }

    suspend fun ensureSidecar(track: AudiobookTrack?) {
        val current = track ?: return
        if (current.id in attemptedSidecars) return
        attemptedSidecars += current.id
        val localPath = current.localPath
        if (localPath.isNullOrBlank()) return
        val loaded = withContext(Dispatchers.IO) { loadSidecarTranscript(File(localPath), current.durationMs) }
        if (loaded != null) {
            sidecars = sidecars + (current.id to loaded)
        }
    }

    fun applyPickedTranscript(
        uri: Uri?,
        track: AudiobookTrack?,
    ) {
        val current = track ?: return
        val picked = uri ?: return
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
            }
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
