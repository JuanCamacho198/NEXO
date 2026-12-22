package com.nexo.presentation.viewmodel.reader.tts

import com.nexo.presentation.viewmodel.reader.SleepTimerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class ReadAloudPrefetchTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val sampleSentences =
        listOf(
            SpokenSentence(index = 0, text = "Primera oración.", charStart = 0, charEnd = 16),
            SpokenSentence(index = 1, text = "Segunda oración.", charStart = 17, charEnd = 33),
            SpokenSentence(index = 2, text = "Tercera oración.", charStart = 34, charEnd = 50),
        )

    private fun installFakePack(
        root: File,
        packId: String,
    ) {
        val dir = File(root, packId)
        dir.mkdirs()
        File(dir, "model.onnx").writeText("fake-model")
        File(dir, "voices.bin").writeText("fake-voices")
        File(dir, "tokens.txt").writeText("a 0\n")
        File(dir, "espeak-ng-data").mkdirs()
        File(dir, VoicePackManager.MANIFEST_FILE_NAME).writeText("""{"id":"$packId"}""")
    }

    private class FakeDeviceTtsEngine : TtsEngine {
        override val id: String = VoicePackEngine.DEVICE.wireId
        val spokenTexts = mutableListOf<String>()

        override fun isAvailable(): Boolean = true

        override suspend fun speak(
            text: String,
            languageTag: String?,
            speed: Float,
            onStart: () -> Unit,
        ): Result<Unit> {
            onStart()
            spokenTexts.add(text)
            return Result.success(Unit)
        }

        override fun stop() = Unit

        override fun shutdown() = Unit
    }

    private data class SynthCall(
        val text: String,
        val packId: String,
        val speakerIndex: Int,
        val speed: Float,
    )

    private class FakePcmTtsEngine(
        private val synthGateForText: MutableMap<String, CompletableDeferred<Unit>> = mutableMapOf(),
        private val playGateForSample: MutableMap<Float, CompletableDeferred<Unit>> = mutableMapOf(),
        private val failOnText: ((String) -> Throwable?)? = null,
    ) : PcmTtsEngine {
        override val id: String = "fake-sherpa"
        val synthCalls = mutableListOf<SynthCall>()
        val cancelledSynthTexts = mutableListOf<String>()
        val playedMarkers = mutableListOf<Float>()
        var stopCount: Int = 0
            private set

        private var nextMarker = 1f
        private val markerByText = mutableMapOf<String, Float>()

        override fun isAvailable(): Boolean = true

        override suspend fun synthesize(
            text: String,
            packId: String,
            speakerIndex: Int,
            speed: Float,
        ): Result<SynthesizedAudio> {
            synthCalls.add(SynthCall(text, packId, speakerIndex, speed))
            failOnText?.invoke(text)?.let { return Result.failure(it) }
            try {
                synthGateForText[text]?.await()
            } catch (cancelled: CancellationException) {
                cancelledSynthTexts.add(text)
                throw cancelled
            }
            val marker = markerByText.getOrPut(text) { nextMarker++ }
            return Result.success(SynthesizedAudio(floatArrayOf(marker), 24_000))
        }

        override suspend fun playPcm(
            audio: SynthesizedAudio,
            onStart: () -> Unit,
            onDone: () -> Unit,
            onError: (Throwable) -> Unit,
        ): Result<Unit> {
            onStart()
            val marker = audio.samples.firstOrNull() ?: 0f
            playedMarkers.add(marker)
            playGateForSample[marker]?.await()
            onDone()
            return Result.success(Unit)
        }

        override suspend fun speak(
            text: String,
            languageTag: String?,
            speed: Float,
            onStart: () -> Unit,
        ): Result<Unit> = Result.success(Unit)

        override fun pause() = Unit

        override fun resume() = Unit

        override fun stop() {
            stopCount++
        }

        override fun shutdown() = Unit
    }

    @Test
    fun `1-sentence lookahead prefetch hits without re-synthesizing sentence N plus 1`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val root = tempFolder.newFolder("tts-models")
            installFakePack(root, VoicePackCatalog.KOKORO_HD_ID)

            val voicePackManager = VoicePackManager(modelsRootDir = root, scope = this, ioDispatcher = dispatcher)
            val deviceEngine = FakeDeviceTtsEngine()
            val playGateSentence0 = CompletableDeferred<Unit>()
            val neuralEngine =
                FakePcmTtsEngine(
                    playGateForSample = mutableMapOf(1f to playGateSentence0),
                )
            val sleepTimer = SleepTimerManager(backgroundScope)
            val manager =
                ReadAloudManager(
                    scope = backgroundScope,
                    ttsEngine = deviceEngine,
                    voicePackManager = voicePackManager,
                    sleepTimerManager = sleepTimer,
                    neuralEngine = neuralEngine,
                    ioDispatcher = dispatcher,
                )

            manager.selectVoice(VoicePackCatalog.KOKORO_HD_ID, "ef_dora")
            manager.startWithSentences(sampleSentences)
            testScheduler.runCurrent()

            // While sentence 0 is still playing (blocked on playGateSentence0),
            // sentence 1 MUST already have been prefetched in the background!
            assertEquals(
                listOf("Primera oración.", "Segunda oración."),
                neuralEngine.synthCalls.map { it.text },
            )
            assertEquals(listOf(1f), neuralEngine.playedMarkers)

            // Release sentence 0 playback; sentences 1 and 2 should play to completion.
            playGateSentence0.complete(Unit)
            testScheduler.runCurrent()
            advanceUntilIdle()

            // Every sentence synthesized exactly ONCE (sentence 1 & 2 were prefetch hits).
            assertEquals(
                listOf("Primera oración.", "Segunda oración.", "Tercera oración."),
                neuralEngine.synthCalls.map { it.text },
            )
            assertEquals(listOf(1f, 2f, 3f), neuralEngine.playedMarkers)
            assertTrue(deviceEngine.spokenTexts.isEmpty())
            manager.close()
        }

    @Test
    fun `seek via nextSentence cancels in-flight prefetch immediately`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val root = tempFolder.newFolder("tts-models")
            installFakePack(root, VoicePackCatalog.KOKORO_HD_ID)

            val voicePackManager = VoicePackManager(modelsRootDir = root, scope = this, ioDispatcher = dispatcher)
            val deviceEngine = FakeDeviceTtsEngine()
            val playGateSentence0 = CompletableDeferred<Unit>()
            val prefetchGateSentence1 = CompletableDeferred<Unit>()
            val neuralEngine =
                FakePcmTtsEngine(
                    synthGateForText = mutableMapOf("Segunda oración." to prefetchGateSentence1),
                    playGateForSample = mutableMapOf(1f to playGateSentence0),
                )
            val manager =
                ReadAloudManager(
                    scope = backgroundScope,
                    ttsEngine = deviceEngine,
                    voicePackManager = voicePackManager,
                    sleepTimerManager = SleepTimerManager(backgroundScope),
                    neuralEngine = neuralEngine,
                    ioDispatcher = dispatcher,
                )

            manager.selectVoice(VoicePackCatalog.KOKORO_HD_ID)
            manager.startWithSentences(sampleSentences)
            testScheduler.runCurrent()

            // Sentence 1 prefetch is in-flight while sentence 0 plays.
            assertTrue(manager.hasPendingPrefetch())

            // Seeking via nextSentence must cancel the in-flight prefetch immediately.
            manager.nextSentence()
            testScheduler.runCurrent()

            assertTrue(neuralEngine.cancelledSynthTexts.contains("Segunda oración."))
            assertTrue(neuralEngine.stopCount > 0)
            manager.close()
        }

    @Test
    fun `setSpeed and selectVoice cancel in-flight prefetch and apply updated parameters`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val root = tempFolder.newFolder("tts-models")
            installFakePack(root, VoicePackCatalog.KOKORO_HD_ID)
            installFakePack(root, VoicePackCatalog.PIPER_ES_MX_ID)

            val voicePackManager = VoicePackManager(modelsRootDir = root, scope = this, ioDispatcher = dispatcher)
            val deviceEngine = FakeDeviceTtsEngine()
            val playGateSentence0 = CompletableDeferred<Unit>()
            val prefetchGateSentence1 = CompletableDeferred<Unit>()
            val neuralEngine =
                FakePcmTtsEngine(
                    synthGateForText = mutableMapOf("Segunda oración." to prefetchGateSentence1),
                    playGateForSample = mutableMapOf(1f to playGateSentence0),
                )
            val manager =
                ReadAloudManager(
                    scope = backgroundScope,
                    ttsEngine = deviceEngine,
                    voicePackManager = voicePackManager,
                    sleepTimerManager = SleepTimerManager(backgroundScope),
                    neuralEngine = neuralEngine,
                    ioDispatcher = dispatcher,
                )

            manager.selectVoice(VoicePackCatalog.KOKORO_HD_ID)
            manager.startWithSentences(sampleSentences)
            testScheduler.runCurrent()
            assertTrue(manager.hasPendingPrefetch())

            // Changing speed cancels in-flight prefetch and re-synthesizes at 1.5x.
            manager.setSpeed(1.5f)
            testScheduler.runCurrent()
            assertTrue(neuralEngine.cancelledSynthTexts.contains("Segunda oración."))
            assertTrue(neuralEngine.synthCalls.any { it.text == "Primera oración." && it.speed == 1.5f })

            // Switching voice pack cancels in-flight prefetch and synthesizes with new packId.
            manager.selectVoice(VoicePackCatalog.PIPER_ES_MX_ID)
            testScheduler.runCurrent()
            assertTrue(
                neuralEngine.synthCalls.any {
                    it.text == "Primera oración." && it.packId == VoicePackCatalog.PIPER_ES_MX_ID
                },
            )
            manager.close()
        }

    @Test
    fun `neural synthesis error falls back gracefully to device TTS with explicit user notice`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val root = tempFolder.newFolder("tts-models")
            installFakePack(root, VoicePackCatalog.KOKORO_HD_ID)

            val voicePackManager = VoicePackManager(modelsRootDir = root, scope = this, ioDispatcher = dispatcher)
            val deviceEngine = FakeDeviceTtsEngine()
            val neuralEngine =
                FakePcmTtsEngine(
                    failOnText = { IllegalStateException("sherpa-onnx AAR not bundled") },
                )
            val notices = mutableListOf<String>()
            val manager =
                ReadAloudManager(
                    scope = backgroundScope,
                    ttsEngine = deviceEngine,
                    voicePackManager = voicePackManager,
                    sleepTimerManager = SleepTimerManager(backgroundScope),
                    neuralEngine = neuralEngine,
                    onNotice = { notices.add(it) },
                    ioDispatcher = dispatcher,
                )

            manager.selectVoice(VoicePackCatalog.KOKORO_HD_ID)
            manager.startWithSentences(sampleSentences.take(2))
            testScheduler.runCurrent()
            advanceUntilIdle()

            // Device TTS spoke both sentences seamlessly as fallback.
            assertEquals(listOf("Primera oración.", "Segunda oración."), deviceEngine.spokenTexts)
            // Explicit user-facing notice was emitted once (no silent failure, no spam).
            assertEquals(1, notices.size)
            assertTrue(notices.first().contains("sherpa-onnx AAR not bundled"))
            manager.close()
        }

    @Test
    fun `SherpaOnnxTtsEngine caches session per packId and releases previous session on pack switch`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val root = tempFolder.newFolder("tts-models")
            installFakePack(root, VoicePackCatalog.KOKORO_HD_ID)
            installFakePack(root, VoicePackCatalog.PIPER_ES_MX_ID)

            val voicePackManager = VoicePackManager(modelsRootDir = root, scope = this, ioDispatcher = dispatcher)
            var createdSessions = 0
            var releasedSessions = 0
            val adapter =
                object : SherpaOnnxRuntimeAdapter {
                    override fun isRuntimePresent(): Boolean = true

                    override fun unavailableReason(): String = ""

                    override fun createSession(
                        modelFiles: InstalledModelFiles,
                        numThreads: Int,
                        provider: String,
                    ): SherpaOnnxSession {
                        createdSessions++
                        return object : SherpaOnnxSession {
                            override fun generate(
                                text: String,
                                speakerId: Int,
                                speed: Float,
                            ): SynthesizedAudio = SynthesizedAudio(floatArrayOf(0.5f), 24_000)

                            override fun release() {
                                releasedSessions++
                            }
                        }
                    }
                }

            val engine =
                SherpaOnnxTtsEngine(
                    voicePackManager = voicePackManager,
                    runtimeAdapter = adapter,
                    synthDispatcher = dispatcher,
                )

            assertTrue(engine.isAvailable())
            assertTrue(engine.synthesize("Uno", VoicePackCatalog.KOKORO_HD_ID, 28, 1.0f).isSuccess)
            assertTrue(engine.synthesize("Dos", VoicePackCatalog.KOKORO_HD_ID, 28, 1.0f).isSuccess)
            // Cached: only 1 session created for two consecutive sentences on the same pack.
            assertEquals(1, createdSessions)
            assertEquals(0, releasedSessions)

            // Switching to Piper releases the cached Kokoro session and creates a new one.
            assertTrue(engine.synthesize("Tres", VoicePackCatalog.PIPER_ES_MX_ID, 0, 1.0f).isSuccess)
            assertEquals(2, createdSessions)
            assertEquals(1, releasedSessions)

            engine.shutdown()
            assertFalse(engine.isAvailable())
            assertEquals(2, releasedSessions)
        }
}
