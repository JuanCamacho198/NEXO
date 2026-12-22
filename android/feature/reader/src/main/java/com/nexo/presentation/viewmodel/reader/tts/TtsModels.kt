package com.nexo.presentation.viewmodel.reader.tts

import org.readium.r2.shared.publication.Locator

enum class VoicePackEngine(
    val wireId: String,
) {
    DEVICE("device"),
    SHERPA_KOKORO("sherpa-kokoro"),
    SHERPA_PIPER("sherpa-piper"),
}

data class VoiceSpeaker(
    val id: String,
    val speakerIndex: Int,
    val label: String,
    val languageTag: String,
)

data class VoicePack(
    val id: String,
    val engine: VoicePackEngine,
    val tier: String,
    val titleEs: String,
    val titleEn: String,
    val subtitleEs: String,
    val subtitleEn: String,
    val badgeEs: String,
    val badgeEn: String,
    val language: String,
    val region: String,
    val sizeBytes: Long,
    val sha256: String,
    val downloadUrl: String,
    val license: String,
    val speakers: List<VoiceSpeaker> = emptyList(),
) {
    val isBuiltIn: Boolean
        get() = engine == VoicePackEngine.DEVICE

    val sizeMb: Int
        get() = ((sizeBytes + (BYTES_PER_MB / 2)) / BYTES_PER_MB).toInt()

    fun localizedTitle(isSpanish: Boolean): String = if (isSpanish) titleEs else titleEn

    fun localizedSubtitle(isSpanish: Boolean): String = if (isSpanish) subtitleEs else subtitleEn

    fun localizedBadge(isSpanish: Boolean): String = if (isSpanish) badgeEs else badgeEn

    companion object {
        private const val BYTES_PER_MB = 1024L * 1024L
    }
}

sealed interface VoicePackStatus {
    data object NotInstalled : VoicePackStatus

    data class Downloading(
        val bytesDownloaded: Long,
        val totalBytes: Long,
    ) : VoicePackStatus {
        val progress: Float
            get() =
                if (totalBytes > 0L) {
                    (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }

        val percent: Int
            get() = (progress * 100f).toInt().coerceIn(0, 100)
    }

    data object Verifying : VoicePackStatus

    data class Installed(
        val installedBytes: Long = 0L,
    ) : VoicePackStatus

    data class Error(
        val message: String,
    ) : VoicePackStatus
}

data class SpokenSentence(
    val index: Int,
    val text: String,
    val charStart: Int,
    val charEnd: Int,
    val chapterHref: String? = null,
    val progression: Double = 0.0,
)

enum class ReadAloudStatus {
    IDLE,
    LOADING,
    PLAYING,
    PAUSED,
    ERROR,
}

data class ReadAloudUiState(
    val isBarVisible: Boolean = false,
    val status: ReadAloudStatus = ReadAloudStatus.IDLE,
    val currentSentenceIndex: Int = 0,
    val totalSentences: Int = 0,
    val currentSentence: SpokenSentence? = null,
    val speed: Float = 1.0f,
    val selectedPackId: String = VoicePackCatalog.DEVICE_ID,
    val selectedSpeakerId: String? = null,
    val errorMessage: String? = null,
    val activeHighlightLocator: Locator? = null,
    val showVoicePicker: Boolean = false,
) {
    val isPlaying: Boolean
        get() = status == ReadAloudStatus.PLAYING

    val isLoading: Boolean
        get() = status == ReadAloudStatus.LOADING
}

object VoicePackCatalog {
    const val DEVICE_ID = "device"
    const val KOKORO_HD_ID = "kokoro-hd"
    const val PIPER_ES_MX_ID = "piper-es-mx"
    const val PIPER_ES_ES_ID = "piper-es-es"
    const val PIPER_ES_AR_ID = "piper-es-ar"

    const val CELLULAR_WARN_THRESHOLD_BYTES: Long = 50L * 1024L * 1024L

    val SPEED_OPTIONS: List<Float> = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)

    val packs: List<VoicePack> =
        listOf(
            VoicePack(
                id = DEVICE_ID,
                engine = VoicePackEngine.DEVICE,
                tier = "device",
                titleEs = "Voz del dispositivo",
                titleEn = "Device voice",
                subtitleEs = "Lista para usar sin descargar nada. Usa las voces instaladas en tu sistema.",
                subtitleEn = "Ready to use with zero downloads. Uses your system's installed voices.",
                badgeEs = "Integrada",
                badgeEn = "Built-in",
                language = "multi",
                region = "system",
                sizeBytes = 0L,
                sha256 = "",
                downloadUrl = "",
                license = "System",
                speakers = emptyList(),
            ),
            VoicePack(
                id = KOKORO_HD_ID,
                engine = VoicePackEngine.SHERPA_KOKORO,
                tier = "hd",
                titleEs = "Natural HD",
                titleEn = "Natural HD",
                subtitleEs = "Entonación natural estilo audiolibro. Ideal para sesiones largas.",
                subtitleEn = "Natural audiobook-style narration. Ideal for long sessions.",
                badgeEs = "Recomendada",
                badgeEn = "Recommended",
                language = "es",
                region = "neutral",
                sizeBytes = 349_886_476L,
                sha256 = "",
                downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-multi-lang-v1_0.tar.bz2",
                license = "Apache-2.0",
                speakers =
                    listOf(
                        VoiceSpeaker(id = "ef_dora", speakerIndex = 28, label = "Dora · ES", languageTag = "es"),
                        VoiceSpeaker(id = "em_alex", speakerIndex = 29, label = "Alex · ES", languageTag = "es"),
                        VoiceSpeaker(id = "af_bella", speakerIndex = 2, label = "Bella · EN", languageTag = "en-US"),
                        VoiceSpeaker(id = "af_heart", speakerIndex = 0, label = "Heart · EN", languageTag = "en-US"),
                    ),
            ),
            VoicePack(
                id = PIPER_ES_MX_ID,
                engine = VoicePackEngine.SHERPA_PIPER,
                tier = "light",
                titleEs = "Ligera · Español (México)",
                titleEn = "Light · Spanish (Mexico)",
                subtitleEs = "Respuesta instantánea, mínimo consumo de batería y acento mexicano.",
                subtitleEn = "Instant response, minimal battery usage, and Mexican Spanish accent.",
                badgeEs = "Acento MX",
                badgeEn = "MX Accent",
                language = "es",
                region = "MX",
                sizeBytes = 67_196_497L,
                sha256 = "",
                downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-es_MX-ald-medium.tar.bz2",
                license = "MIT",
                speakers =
                    listOf(
                        VoiceSpeaker(id = "es_mx_ald", speakerIndex = 0, label = "Ald · MX", languageTag = "es-MX"),
                    ),
            ),
            VoicePack(
                id = PIPER_ES_ES_ID,
                engine = VoicePackEngine.SHERPA_PIPER,
                tier = "light",
                titleEs = "Ligera · Español (España)",
                titleEn = "Light · Spanish (Spain)",
                subtitleEs = "Respuesta instantánea, mínimo consumo de batería y acento peninsular.",
                subtitleEn = "Instant response, minimal battery usage, and Peninsular Spanish accent.",
                badgeEs = "Acento ES",
                badgeEn = "ES Accent",
                language = "es",
                region = "ES",
                sizeBytes = 67_184_952L,
                sha256 = "",
                downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-es_ES-davefx-medium.tar.bz2",
                license = "MIT",
                speakers =
                    listOf(
                        VoiceSpeaker(id = "es_es_davefx", speakerIndex = 0, label = "Dave · ES", languageTag = "es-ES"),
                    ),
            ),
            VoicePack(
                id = PIPER_ES_AR_ID,
                engine = VoicePackEngine.SHERPA_PIPER,
                tier = "light",
                titleEs = "Ligera · Español (Argentina)",
                titleEn = "Light · Spanish (Argentina)",
                subtitleEs = "Respuesta instantánea, mínimo consumo de batería y acento rioplatense.",
                subtitleEn = "Instant response, minimal battery usage, and Rioplatense Spanish accent.",
                badgeEs = "Acento AR",
                badgeEn = "AR Accent",
                language = "es",
                region = "AR",
                sizeBytes = 115_562_134L,
                sha256 = "",
                downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-es_AR-daniela-high.tar.bz2",
                license = "MIT",
                speakers =
                    listOf(
                        VoiceSpeaker(id = "es_ar_daniela", speakerIndex = 0, label = "Daniela · AR", languageTag = "es-AR"),
                    ),
            ),
        )

    fun findById(id: String): VoicePack? = packs.firstOrNull { it.id == id }
}
