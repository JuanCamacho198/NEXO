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
    val sizeBytes: Long = 0L,
    val sha256: String = "",
    val publishedAt: String = "",
) {
    /** What changed for the reader, from the release notes (see `packages/release-notes-fixtures`). */
    val highlights: List<String> by lazy { releaseHighlights(notes) }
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
