package com.nexo.data.sync

import com.nexo.domain.model.ReadingPosition
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.OffsetDateTime

private const val AUDIO_MIME_TYPE = "audio/mpeg"
private const val PERCENT_SCALE = 2
private const val PROGRESSION_SCALE = 4

/** One track as the canonical progress contract describes it. */
data class AudiobookProgressTrack(
    val fileName: String,
    val durationMs: Long,
)

/** Result of writing an audio position to the sync contract columns. */
data class AudiobookProgressWrite(
    val cfiLocation: String,
    val percentage: Double,
    val locatorJson: String,
)

/** A persisted `reading_progress` row's location and last-write-wins timestamp. */
data class AudiobookProgressRow(
    val cfiLocation: String,
    val updatedAt: String,
)

/** Where the player should start, and which row supplied the position. */
data class OpenedAudiobookPosition(
    val trackIndex: Int,
    val positionMs: Long,
    val from: String,
)

/**
 * Canonical audio reading-position codec shared with desktop (`audiobookProgress.ts`)
 * through `packages/sync-contract-fixtures/audiobook-progress.json`.
 */
object AudiobookProgressCodec {
    fun write(
        trackIndex: Int,
        positionMs: Long,
        tracks: List<AudiobookProgressTrack>,
    ): AudiobookProgressWrite? {
        if (tracks.isEmpty()) return null
        val totalDurationMs = tracks.sumOf { it.durationMs.coerceAtLeast(0L) }
        if (totalDurationMs <= 0L) return null

        val clampedTrackIndex = trackIndex.coerceIn(0, tracks.lastIndex)
        val track = tracks[clampedTrackIndex]
        val durationMs = track.durationMs.coerceAtLeast(0L)
        val clampedPositionMs = positionMs.coerceIn(0L, durationMs)
        val previousDurationMs = tracks.take(clampedTrackIndex).sumOf { it.durationMs.coerceAtLeast(0L) }
        val globalPositionMs = previousDurationMs + clampedPositionMs

        val progression = globalPositionMs.toDouble() / totalDurationMs.toDouble()
        val percentage = round(progression * 100.0, PERCENT_SCALE)
        val totalProgression = round(progression, PROGRESSION_SCALE)
        val locator =
            buildJsonObject {
                put("href", track.fileName)
                put("type", AUDIO_MIME_TYPE)
                putJsonObject("locations") {
                    put("trackIndex", clampedTrackIndex)
                    put("positionMs", clampedPositionMs)
                    put("totalDurationMs", totalDurationMs)
                    put("totalProgression", JsonPrimitive(totalProgression))
                }
            }
        return AudiobookProgressWrite(
            cfiLocation = ReadingPosition.AudioPosition(clampedTrackIndex, clampedPositionMs).encode(),
            percentage = percentage,
            locatorJson = locator.toString(),
        )
    }

    fun read(cfiLocation: String?): ReadingPosition.AudioPosition? = cfiLocation?.let { ReadingPosition.decode(it) } as? ReadingPosition.AudioPosition

    fun open(
        local: AudiobookProgressRow?,
        remote: AudiobookProgressRow?,
    ): OpenedAudiobookPosition? {
        val localPosition = read(local?.cfiLocation)
        val remotePosition = read(remote?.cfiLocation)
        val localTime = local?.updatedAt?.let(::parseTimestamp)
        val remoteTime = remote?.updatedAt?.let(::parseTimestamp)

        if (remotePosition != null &&
            remoteTime != null &&
            (localPosition == null || (localTime != null && remoteTime > localTime))
        ) {
            return OpenedAudiobookPosition(remotePosition.trackIndex, remotePosition.positionMs, FROM_REMOTE)
        }
        return localPosition?.let { OpenedAudiobookPosition(it.trackIndex, it.positionMs, FROM_LOCAL) }
    }

    private fun round(
        value: Double,
        scale: Int,
    ): Double = BigDecimal.valueOf(value).setScale(scale, RoundingMode.HALF_UP).toDouble()

    private fun parseTimestamp(raw: String): Instant? {
        if (raw.isBlank()) return null
        return runCatching { OffsetDateTime.parse(raw).toInstant() }
            .recoverCatching { Instant.parse(raw) }
            .getOrNull()
    }

    private const val FROM_LOCAL = "local"
    private const val FROM_REMOTE = "remote"
}
