package com.riya.assistant.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.riya.assistant.MainActivity
import com.riya.assistant.core.model.AssistantState
import com.riya.assistant.core.model.RiyaSettings
import com.riya.assistant.service.WakeBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.io.File

/**
 * Offline wake-word listener.
 *
 * This service deliberately does NOT use Android SpeechRecognizer. It keeps one
 * AudioRecord stream open while idle and runs Sherpa-ONNX keyword spotting locally.
 * The microphone is released as soon as a wake phrase is detected or the assistant
 * takes over the microphone for a command/conversation.
 */
class RiyaVoiceForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "nexa_background_voice_channel"
        const val NOTIFICATION_ID = 4010
        const val ACTION_STOP = "com.riya.assistant.action.STOP_WAKE"
        private const val TAG = "MeghnaOfflineWake"
        private const val SAMPLE_RATE = 16_000
        private const val MODEL_ARCHIVE_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/" +
                "sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20.tar.bz2"
        private const val MODEL_DIR = "nexa-kws-zipformer-zh-en"
    }

    private val main = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wakeSettings = RiyaSettings()
    private var keywordSpotter: KeywordSpotter? = null
    private var stream: OnlineStream? = null
    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null
    private val wakeAlreadyHandled = AtomicBoolean(false)

    @Volatile private var running = false
    @Volatile private var paused = false
    @Volatile private var capturing = false
    private var idleChecks = 0

    private val loopRunnable = Runnable { startOfflineCapture() }
    private val resumeRunnable = Runnable { resumeIfIdle() }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val micGranted = androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!micGranted) {
            stopSelf()
            return
        }
        try {
            startForeground(NOTIFICATION_ID, buildNotification("Preparing offline wake-word engine…"))
        } catch (e: Exception) {
            Log.e(TAG, "Unable to start foreground service", e)
            stopSelf()
            return
        }

        running = true
        WakeBridge.pauseCallback = { main.post { pauseUntilIdle() } }

        ioScope.launch {
            try {
                val ds = com.riya.assistant.core.storage.SettingsDataStore(
                    applicationContext,
                    com.riya.assistant.core.security.KeystoreCryptoManager()
                )
                wakeSettings = ds.settingsFlow.first()
                ioScope.launch {
                    ds.settingsFlow.collect { latest -> wakeSettings = latest }
                }

                val modelDir = ensureModelInstalled()
                val model = createKeywordSpotter(modelDir)
                keywordSpotter = model

                main.post {
                    updateNotification("Offline wake-word active · Say Hey Meghna")
                    startOfflineCapture()
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Offline wake-word initialization failed", t)
                main.post {
                    updateNotification("Offline wake-word setup failed · Open Meghna to retry")
                    // Do not silently fall back to SpeechRecognizer: that is the source
                    // of the repeated system cue sounds this build is replacing.
                    stopSelf()
                }
            }
        }
    }

    private fun ensureModelInstalled(): File {
        val modelDir = File(filesDir, MODEL_DIR)
        val encoder = File(modelDir, "encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx")
        val decoder = File(modelDir, "decoder-epoch-13-avg-2-chunk-16-left-64.onnx")
        val joiner = File(modelDir, "joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx")
        val tokens = File(modelDir, "tokens.txt")
        val keywords = File(modelDir, "keywords.txt")
        if (encoder.length() > 100_000 && decoder.length() > 50_000 &&
            joiner.length() > 20_000 && tokens.exists() && keywords.exists()
        ) {
            keywords.writeText(buildKeywordsText())
            return modelDir
        }

        updateNotification("Downloading offline wake-word model (one-time setup)…")
        modelDir.mkdirs()
        val archive = File(cacheDir, "nexa-kws-model.tar.bz2")
        val connection = java.net.URL(MODEL_ARCHIVE_URL).openConnection() as java.net.HttpURLConnection
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            connection.instanceFollowRedirects = true
            connection.connect()
            if (connection.responseCode !in 200..299) {
                error("Model download failed: HTTP ${connection.responseCode}")
            }
            connection.inputStream.use { input ->
                archive.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }

        val required = setOf(
            encoder.name, decoder.name, joiner.name, "tokens.txt"
        )
        val found = mutableSetOf<String>()
        org.apache.commons.compress.archivers.tar.TarArchiveInputStream(
            org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream(
                java.io.BufferedInputStream(java.io.FileInputStream(archive))
            )
        ).use { tar ->
            while (true) {
                val entry = tar.nextTarEntry ?: break
                val baseName = entry.name.substringAfterLast('/')
                if (entry.isFile && baseName in required) {
                    val destination = File(modelDir, baseName)
                    destination.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = tar.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                    found += baseName
                }
            }
        }
        archive.delete()
        check(found.containsAll(required)) {
            "Wake-word model archive is incomplete. Found: $found"
        }

        // English phoneme tokens for the wake phrases. "Meghna" is pronounced
        // NEK-suh; all three variants are accepted by the local KWS decoder.
        keywords.writeText(buildKeywordsText())
        return modelDir
    }

    /**
     * Many pronunciations of the name so a slightly "off" Meghna still triggers:
     * Meghna / Maghna / Megna / Meghana / Megha / Meeghna, with Hey / Hi / Ok prefixes.
     */
    private fun buildKeywordsText(): String {
        val names = listOf(
            "M EY1 G N AH0", "M EH1 G N AH0", "M AE1 G N AH0", "M AA1 G N AH0",
            "M IY1 G N AH0", "M EH1 G AH0 N AH0", "M EY1 G AH0 N AH0",
            "M EH1 K N AH0", "M EH1 G AH0", "N EH1 G N AH0"
        )
        val prefixes = listOf(
            "" to "MEGHNA", "HH EY1" to "HEY_MEGHNA", "HH AY1" to "HEY_MEGHNA", "OW1 K EY1" to "OK_MEGHNA"
        )
        val sb = StringBuilder()
        for ((prefix, label) in prefixes) for (n in names) {
            sb.append(if (prefix.isEmpty()) n else "$prefix $n").append(" :1.5 #0.12 @").append(label).append('\n')
        }
        return sb.toString()
    }

    private fun createKeywordSpotter(modelDir: File): KeywordSpotter {
        val modelConfig = OnlineModelConfig(
            transducer = OnlineTransducerModelConfig(
                encoder = File(modelDir, "encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx").absolutePath,
                decoder = File(modelDir, "decoder-epoch-13-avg-2-chunk-16-left-64.onnx").absolutePath,
                joiner = File(modelDir, "joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx").absolutePath
            ),
            tokens = File(modelDir, "tokens.txt").absolutePath,
            numThreads = 1,
            provider = "cpu",
            modelType = "zipformer2"
        )
        val config = KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = modelConfig,
            maxActivePaths = 4,
            keywordsFile = File(modelDir, "keywords.txt").absolutePath,
            keywordsScore = 1.0f,
            keywordsThreshold = 0.15f,
            numTrailingBlanks = 1
        )
        return KeywordSpotter(config = config)
    }

    private fun startOfflineCapture() {
        if (!running || paused || keywordSpotter == null) return
        if (WakeBridge.busyProvider?.invoke() == true) {
            scheduleResume(800L)
            return
        }
        if (captureThread?.isAlive == true) {
            scheduleResume(500L)
            return
        }

        val minBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBytes <= 0) {
            Log.e(TAG, "Invalid AudioRecord buffer size: $minBytes")
            scheduleResume(3000L)
            return
        }

        val recorder = try {
            val vr = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBytes * 2, SAMPLE_RATE * 2 / 5)
            )
            if (vr.state == AudioRecord.STATE_INITIALIZED) vr else {
                runCatching { vr.release() }
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBytes * 2, SAMPLE_RATE * 2 / 5)
                )
            }
        } catch (t: Throwable) {
            Log.e(TAG, "AudioRecord creation failed", t)
            scheduleResume(3000L)
            return
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder.release() }
            scheduleResume(3000L)
            return
        }

        val kws = keywordSpotter ?: run {
            recorder.release()
            return
        }
        val kwsStream = try {
            kws.createStream()
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to create KWS stream", t)
            recorder.release()
            scheduleResume(3000L)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
            runCatching {
                if (android.media.audiofx.AcousticEchoCanceler.isAvailable()) {
                    android.media.audiofx.AcousticEchoCanceler.create(recorder.audioSessionId)?.enabled = true
                }
                if (android.media.audiofx.NoiseSuppressor.isAvailable()) {
                    android.media.audiofx.NoiseSuppressor.create(recorder.audioSessionId)?.enabled = true
                }
            }
        }
        audioRecord = recorder
        stream = kwsStream
        wakeAlreadyHandled.set(false)
        try {
            recorder.startRecording()
        } catch (t: Throwable) {
            Log.e(TAG, "AudioRecord start failed", t)
            cleanupCapture()
            scheduleResume(3000L)
            return
        }

        capturing = true
        updateNotification("Offline wake-word active · Say Hey Meghna")
        captureThread = Thread({ captureLoop(recorder, kwsStream, kws) }, "MeghnaOfflineKws").apply {
            priority = Thread.MIN_PRIORITY + 2
            start()
        }
    }

    private fun captureLoop(recorder: AudioRecord, kwsStream: OnlineStream, kws: KeywordSpotter) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_MORE_FAVORABLE)
        val chunkSize = 320 // 20 ms at 16 kHz for near-instant wake detection
        val shortBuffer = ShortArray(chunkSize)
        val floatBuffer = FloatArray(chunkSize)
        val ringCapacity = SAMPLE_RATE * 2 // last 2.0 seconds of audio for speaker voiceprint check
        val audioRing = FloatArray(ringCapacity)
        var ringWritePos = 0
        var ringFilled = 0
        var silentChunks = 0
        try {
            while (running && capturing && !paused) {
                val read = recorder.read(shortBuffer, 0, shortBuffer.size)
                if (read <= 0) continue
                var peak = 0
                for (i in 0 until read) {
                    val s = shortBuffer[i].toInt()
                    val absVal = if (s < 0) -s else s
                    if (absVal > peak) peak = absVal
                    val f = s * (1.0f / 32768.0f)
                    floatBuffer[i] = f
                    audioRing[ringWritePos] = f
                    ringWritePos = (ringWritePos + 1) % ringCapacity
                    if (ringFilled < ringCapacity) ringFilled++
                }
                // Skip heavy ONNX neural decoding during extended dead silence to save CPU/battery
                if (peak < 28) {
                    silentChunks++
                    if (silentChunks > 40) continue
                } else {
                    silentChunks = 0
                }
                val samples = if (read == chunkSize) floatBuffer else floatBuffer.copyOf(read)
                kwsStream.acceptWaveform(samples, SAMPLE_RATE)
                while (kws.isReady(kwsStream)) {
                    kws.decode(kwsStream)
                    val result = kws.getResult(kwsStream)
                    if (result.keyword.isNotBlank()) {
                        // Biometric Voiceprint Lock: if "Only My Voice" is enabled and enrolled, verify speaker identity first
                        if (wakeSettings.onlyOwnerVoice && wakeSettings.ownerVoiceprintCsv.isNotBlank() && ringFilled >= 3200) {
                            val enrolled = com.riya.assistant.voice.OwnerVoiceprintEngine.deserialize(wakeSettings.ownerVoiceprintCsv)
                            if (enrolled.isNotEmpty()) {
                                val recentSamples = FloatArray(ringFilled)
                                val startIdx = (ringWritePos - ringFilled + ringCapacity) % ringCapacity
                                for (k in 0 until ringFilled) {
                                    recentSamples[k] = audioRing[(startIdx + k) % ringCapacity]
                                }
                                val liveVec = com.riya.assistant.voice.OwnerVoiceprintEngine.extractEmbedding(
                                    applicationContext, recentSamples, allowNetworkDownload = false
                                )
                                val sim = if (liveVec != null) {
                                    com.riya.assistant.voice.OwnerVoiceprintEngine.cosineSimilarity(enrolled, liveVec)
                                } else 0f
                                if (sim < 0.86f) {
                                    Log.i(TAG, "Ignored non-owner voice wake attempt (similarity=$sim)")
                                    kws.reset(kwsStream)
                                    continue
                                }
                            }
                        }
                        if (wakeAlreadyHandled.compareAndSet(false, true)) {
                            val label = result.keyword.uppercase()
                            val phrase = when {
                                label.contains("OK_MEGHNA") -> "Ok Meghna"
                                label.contains("HEY_MEGHNA") -> "Hey Meghna"
                                else -> "Meghna"
                            }
                            main.post { onWakeHeard(phrase) }
                            return
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            if (running && !paused) Log.e(TAG, "Offline wake capture failed", t)
        } finally {
            capturing = false
            cleanupCapture(recorder, kwsStream)
        }
    }

    @Suppress("DEPRECATION")
    private fun wakeDeviceScreenIfLocked() {
        runCatching {
            val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
            if (!pm.isInteractive) {
                val wl = pm.newWakeLock(
                    android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                        android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP or
                        android.os.PowerManager.ON_AFTER_RELEASE,
                    "nexa:wake_on_phrase"
                )
                wl.acquire(4_000L)
            }
        }
    }

    private fun pauseAnyPlayingMediaNow() {
        runCatching {
            val am = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
            val wasPlaying = am.isMusicActive
            if (wasPlaying) {
                NexaMediaNotificationListener.pausedByNexa = true
            }
            // Request transient audio focus so Spotify/YouTube/players pause or duck immediately
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(attrs)
                    .build()
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(null, android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            }
            // Send direct media session pause (and tap center if Reels/Shorts is active and still playing)
            val res = NexaMediaNotificationListener.dispatchMediaAction(this, "pause")
            val a11y = NexaAccessibilityService.instance
            if (a11y != null && NexaAccessibilityService.isTapPauseAppActive() &&
                (wasPlaying || res == NexaMediaNotificationListener.MediaResult.NO_PLAYER)
            ) {
                a11y.tapScreenCenter()
            }
        }
    }

    private fun onWakeHeard(phrase: String) {
        if (!running || paused) return
        paused = true
        main.removeCallbacks(loopRunnable)
        main.removeCallbacks(resumeRunnable)
        stopCapture()
        // Hand off to the app FIRST (next main-loop tick, AudioRecord is released by the
        // capture thread's finally block); media pause / screen wake / popup run after.
        main.post {
            val handler = WakeBridge.handler
            if (handler != null) {
                handler(phrase)
            } else {
                runCatching {
                    startActivity(
                        Intent(this, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                            .putExtra("nexa_quick_cmd", phrase)
                            .putExtra("nexa_from_wake", true)
                    )
                }
            }
            wakeDeviceScreenIfLocked()
            runCatching {
                NexaOverlayService.showPopup(
                    context = this,
                    state = AssistantState.LISTENING,
                    headline = "Hmm! Tell me Rama",
                    subText = "Meghna is active"
                )
            }
            pauseAnyPlayingMediaNow()
        }
        main.postDelayed(resumeRunnable, 1500L)
    }

    private fun pauseUntilIdle() {
        paused = true
        idleChecks = 0
        main.removeCallbacks(loopRunnable)
        stopCapture()
        main.removeCallbacks(resumeRunnable)
        main.postDelayed(resumeRunnable, 800L)
    }

    private fun resumeIfIdle() {
        if (!running) return
        if (WakeBridge.busyProvider?.invoke() == true) {
            idleChecks = 0
            main.removeCallbacks(resumeRunnable)
            main.postDelayed(resumeRunnable, 800L)
            return
        }
        if (++idleChecks < 2) {
            main.removeCallbacks(resumeRunnable)
            main.postDelayed(resumeRunnable, 800L)
            return
        }
        idleChecks = 0
        paused = false
        main.removeCallbacks(loopRunnable)
        main.postDelayed(loopRunnable, 250L)
    }

    private fun scheduleResume(delayMs: Long) {
        main.removeCallbacks(loopRunnable)
        main.postDelayed(loopRunnable, delayMs)
    }

    private fun stopCapture() {
        capturing = false
        runCatching { audioRecord?.stop() }
    }

    @Synchronized
    private fun cleanupCapture(
        recorder: AudioRecord? = audioRecord,
        kwsStream: OnlineStream? = stream
    ) {
        if (recorder != null) {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
        }
        if (kwsStream != null) runCatching { kwsStream.release() }
        if (audioRecord === recorder) audioRecord = null
        if (stream === kwsStream) stream = null
        if (captureThread === Thread.currentThread()) captureThread = null
    }

    override fun onDestroy() {
        running = false
        paused = true
        main.removeCallbacks(loopRunnable)
        main.removeCallbacks(resumeRunnable)
        stopCapture()
        val worker = captureThread
        runCatching { worker?.join(1000L) }
        cleanupCapture()
        runCatching { keywordSpotter?.release() }
        keywordSpotter = null
        WakeBridge.pauseCallback = null
        ioScope.cancel()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Meghna Offline Wake Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps Meghna ready for offline wake-word detection."
                setSound(null, null)
                enableVibration(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(message: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingOpen = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = Intent(this, RiyaVoiceForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val pendingStop = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Meghna is waiting for its name")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pendingOpen)
            .addAction(0, "Stop", pendingStop)
            .build()
    }

    private fun updateNotification(message: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(message))
    }
}
