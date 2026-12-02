package com.nexo.domain.update

enum class UpdateErrorKind {
    UNREACHABLE,
    MALFORMED,
    OFFLINE,

    /** The running build was not sideloaded, so in-app self-install is refused. */
    MANAGED_INSTALL,
}

data class UpdateCandidate(
    val version: String,
    val versionCode: Int,
    val notes: String,
    val assetUrl: String,
) {
    /** What changed for the reader, from the release notes (see `packages/release-notes-fixtures`). */
    val highlights: List<String> by lazy { releaseHighlights(notes) }
}

/** An update APK on its way down; [totalBytes] is null until the server says. */
data class UpdateDownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long?,
) {
    /** Whole percent downloaded, or null while the size is unknown. */
    val percent: Int?
        get() = totalBytes?.takeIf { it > 0 }?.let { ((downloadedBytes * 100) / it).toInt().coerceIn(0, 100) }
}

sealed interface UpdateCheckOutcome {
    data object Disabled : UpdateCheckOutcome

    data object Deferred : UpdateCheckOutcome

    data object UpToDate : UpdateCheckOutcome

    data class Available(
        val candidate: UpdateCandidate,
    ) : UpdateCheckOutcome

    data class Error(
        val kind: UpdateErrorKind,
    ) : UpdateCheckOutcome
}
