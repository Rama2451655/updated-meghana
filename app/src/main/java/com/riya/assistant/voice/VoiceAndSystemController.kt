package com.riya.assistant.voice

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.riya.assistant.core.model.AssistantState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.riya.assistant.service.WakeBridge
import java.util.Locale
import java.util.UUID

class VoiceAndSystemController(
    private val context: Context,
    private val onStateChanged: (AssistantState) -> Unit,
    private val onPartialSpeech: (String) -> Unit,
    private val onSpeechResult: (String) -> Unit,
    private val onSpeechError: (String) -> Unit,
    private val isContinuousDictationActiveProvider: () -> Boolean
) {
    data class ContactCandidate(
        val displayName: String,
        val phoneNumber: String
    )

    data class AppLaunchOutcome(
        val opened: Boolean,
        val matchedLabel: String?,
        val message: String
    )

    enum class CallLaunchResult {
        DIRECT_CALL_STARTED,
        OPENED_DIALER_FALLBACK,
        FAILED
    }

    enum class ScreenUnlockResult {
        UNLOCKED_OR_DISMISSED,
        PROMPTED_SYSTEM_KEYGUARD
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var activeVoiceName: String = ""
    private var activeRate: Float = 1.04f
    private var activePitch: Float = 1.02f
    private val _availableVoices = MutableStateFlow<List<String>>(emptyList())
    val availableVoices: StateFlow<List<String>> = _availableVoices.asStateFlow()
    @Volatile var lastRmsDb: Float = 0f
    private var speechRecognizer: SpeechRecognizer? = null
    private var onSpeechFinished: (() -> Unit)? = null
    var muteCueStreamsEnabled: Boolean = true
    private var lastLanguageTag: String = "en-IN"
    private var micRetryCount = 0
    private var languageFallbackUsed = false
    @Volatile private var latestPartialText: String = ""
    @Volatile private var turnResultDelivered: Boolean = false
    private var fastCommitRunnable: Runnable? = null

    private fun describeSpeechError(code: Int): String = when (code) {
        1 -> "Network timeout. Check your internet connection."
        2 -> "Network error. Download the offline language pack in Google app settings, or connect to internet."
        3 -> "Microphone audio problem. Close other apps using the mic and try again."
        4 -> "Speech server error. Try again in a moment."
        5 -> "Speech service client error. Update the Google app and try again."
        8 -> "Speech service is busy. Try again."
        9 -> "Microphone permission missing. Allow Microphone for Meghna in phone Settings > Apps > Meghna > Permissions."
        10 -> "Too many requests. Wait a few seconds and try again."
        11 -> "Speech service disconnected. Update or enable the Google app."
        12, 13 -> "This language is not available for speech recognition. Switched to English."
        else -> "Speech recognition error ($code)."
    }

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            ttsReady = (status == TextToSpeech.SUCCESS)
            if (ttsReady) {
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        mainHandler.post { onStateChanged(AssistantState.SPEAKING) }
                    }

                    override fun onDone(utteranceId: String?) {
                        mainHandler.post {
                            releaseSpeechAudioFocus()
                            val next = onSpeechFinished
                            onSpeechFinished = null
                            if (next != null) {
                                next.invoke()
                            } else {
                                onStateChanged(AssistantState.IDLE)
                            }
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        mainHandler.post {
                            releaseSpeechAudioFocus()
                            onSpeechFinished = null
                            onStateChanged(AssistantState.IDLE)
                        }
                    }
                })
            }
        }
    }

    fun requestSpeechAudioFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(false)
                .build()
            audioFocusRequest = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        }
    }

    fun releaseSpeechAudioFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
            audioFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(null)
        }
    }

    fun setVoiceStyle(presetTitle: String, deviceVoiceName: String, rate: Float, pitch: Float) {
        activeVoiceName = deviceVoiceName
        activeRate = rate
        activePitch = pitch
        if (ttsReady && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
            runCatching {
                val voices = tts?.voices.orEmpty()
                val exact = if (deviceVoiceName.isNotBlank()) voices.firstOrNull { it.name == deviceVoiceName } else null
                val presetMatch = exact ?: voices.firstOrNull { v ->
                    when {
                        presetTitle.contains("Telugu", ignoreCase = true) -> v.locale.language.equals("te", ignoreCase = true)
                        presetTitle.contains("Hindi", ignoreCase = true) -> v.locale.language.equals("hi", ignoreCase = true)
                        presetTitle.contains("Alexa", ignoreCase = true) -> v.locale.country.equals("IN", ignoreCase = true) && v.name.contains("female", ignoreCase = true)
                        presetTitle.contains("Siri", ignoreCase = true) -> v.locale.language.equals("en", ignoreCase = true)
                        presetTitle.contains("ChatGPT", ignoreCase = true) -> v.locale.language.equals("en", ignoreCase = true)
                        else -> false
                    }
                }
                if (presetMatch != null) {
                    tts?.voice = presetMatch
                }
            }
        }
    }

    fun speak(
        text: String,
        languageTag: String,
        rate: Float,
        pitch: Float,
        listenAfterDone: Boolean = false,
        onDoneCallback: (() -> Unit)? = null
    ) {
        val cleaned = text.replace(Regex("[*_`#>]"), "").trim()
        if (cleaned.isEmpty()) {
            if (listenAfterDone) mainHandler.post { onDoneCallback?.invoke() }
            return
        }
        if (!ttsReady || tts == null) {
            onStateChanged(AssistantState.IDLE)
            if (listenAfterDone) mainHandler.post { onDoneCallback?.invoke() }
            return
        }

        onSpeechFinished = if (listenAfterDone) onDoneCallback else null
        requestSpeechAudioFocus()

        // Telugu-script text -> Telugu voice; Latin text -> Indian-English voice (reads English replies properly).
        val effectiveTag = when {
            com.riya.assistant.ai.NexaLanguage.hasTeluguScript(cleaned) -> "te-IN"
            languageTag.lowercase().startsWith("te") -> "en-IN"
            else -> languageTag
        }
        val locale = Locale.forLanguageTag(effectiveTag)
        tts?.language = if ((tts?.isLanguageAvailable(locale) ?: TextToSpeech.LANG_MISSING_DATA) >= 0) {
            locale
        } else {
            Locale.getDefault()
        }
        tts?.setSpeechRate(rate.coerceIn(0.85f, 1.15f))
        tts?.setPitch(pitch.coerceIn(0.5f, 2.0f))
        onStateChanged(AssistantState.SPEAKING)
        tts?.speak(cleaned, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
    }

    fun stopSpeaking() {
        onSpeechFinished = null
        releaseSpeechAudioFocus()
        tts?.stop()
        onStateChanged(AssistantState.IDLE)
    }

    /**
     * Silent speech recognition start with zero beep sound.
     */
    private var savedNotificationMuted = false
    private var savedSystemMuted = false

    private fun silenceRecognizerBeeps() {
        runCatching {
            val am = audioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                savedNotificationMuted = am.isStreamMute(AudioManager.STREAM_NOTIFICATION)
                savedSystemMuted = am.isStreamMute(AudioManager.STREAM_SYSTEM)
            }
        }
    }

    private fun restoreRecognizerBeeps() {
        mainHandler.postDelayed({
            runCatching {
                val am = audioManager ?: return@runCatching
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    if (!savedNotificationMuted) {
                        am.isStreamMute(AudioManager.STREAM_NOTIFICATION)
                    }
                    if (!savedSystemMuted) {
                        am.isStreamMute(AudioManager.STREAM_SYSTEM)
                    }
                }
            }
        }, 350L)
    }
    /** Builds the SpeechRecognizer ahead of time so the first wake has no setup delay. */
    fun prewarmRecognizer() {
        mainHandler.post {
            if (speechRecognizer == null) {
                runCatching {
                    if (SpeechRecognizer.isRecognitionAvailable(context)) {
                        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context)
                    }
                }
            }
        }
    }

    fun startListeningSilent(languageTag: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { startListeningSilent(languageTag) }
            return
        }
        lastLanguageTag = languageTag
        val micGranted = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!micGranted) {
            onStateChanged(AssistantState.IDLE)
            onSpeechError(describeSpeechError(9))
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onStateChanged(AssistantState.IDLE)
            onSpeechError("No speech recognition service found. Install or enable the 'Google' app (Play Store) and set it in Settings > Apps > Default apps > Voice input.")
            return
        }
        runCatching { WakeBridge.pauseWakeListening() }
        requestSpeechAudioFocus()
        runCatching {
            val am = audioManager
            if (am != null && am.isMusicActive) {
                com.riya.assistant.service.NexaMediaNotificationListener.dispatchMediaAction(context, "pause")
                val a11y = com.riya.assistant.service.NexaAccessibilityService.instance
                if (a11y != null && com.riya.assistant.service.NexaAccessibilityService.isTapPauseAppActive()) {
                    a11y.tapScreenCenter()
                }
            }
        }
        fastCommitRunnable?.let { mainHandler.removeCallbacks(it) }
        latestPartialText = ""
        turnResultDelivered = false
        onStateChanged(AssistantState.LISTENING)

        val recognizer = speechRecognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also {
            speechRecognizer = it
        }
        runCatching { recognizer.cancel() }
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                micRetryCount = 0
                languageFallbackUsed = false
                onStateChanged(AssistantState.LISTENING)
            }
            override fun onBeginningOfSpeech() = onStateChanged(AssistantState.LISTENING)
            override fun onRmsChanged(rmsdB: Float) { lastRmsDb = rmsdB }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                onStateChanged(AssistantState.THINKING)
                fastCommitRunnable?.let { mainHandler.removeCallbacks(it) }
                val r = Runnable {
                    val snap = latestPartialText.trim()
                    if (!turnResultDelivered && snap.isNotEmpty()) {
                        turnResultDelivered = true
                        latestPartialText = ""
                        onPartialSpeech("")
                        runCatching { recognizer.cancel() }
                        onSpeechResult(snap)
                    }
                }
                fastCommitRunnable = r
                mainHandler.postDelayed(r, 150L)
            }

            override fun onError(error: Int) {
                fastCommitRunnable?.let { mainHandler.removeCallbacks(it) }
                if (turnResultDelivered) return
                val snap = latestPartialText.trim()
                if (snap.isNotEmpty() && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
                    turnResultDelivered = true
                    latestPartialText = ""
                    onPartialSpeech("")
                    onSpeechResult(snap)
                    return
                }
                val languageProblem = error == 12 || error == 13 || error == 2 || error == 11
                if (languageProblem && !languageFallbackUsed && !lastLanguageTag.equals("en-IN", true)) {
                    languageFallbackUsed = true
                    hardResetRecognizer()
                    mainHandler.postDelayed({ startListeningSilent("en-IN") }, 60L)
                    return
                }
                val transientMicError = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                    error == SpeechRecognizer.ERROR_AUDIO ||
                    error == SpeechRecognizer.ERROR_CLIENT
                if (transientMicError && micRetryCount < 4) {
                    micRetryCount++
                    hardResetRecognizer()
                    mainHandler.postDelayed({ startListeningSilent(lastLanguageTag) }, 35L * micRetryCount)
                    return
                }
                micRetryCount = 0
                val isSilenceOrTimeout = error == SpeechRecognizer.ERROR_NO_MATCH ||
                    error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                if (isContinuousDictationActiveProvider() && isSilenceOrTimeout) {
                    mainHandler.postDelayed({
                        if (isContinuousDictationActiveProvider()) {
                            startListeningSilent(lastLanguageTag)
                        }
                    }, 150L)
                    return
                }
                onPartialSpeech("")
                onStateChanged(AssistantState.IDLE)
                if (!isSilenceOrTimeout) {
                    onSpeechError(describeSpeechError(error))
                }
            }

            override fun onResults(results: Bundle?) {
                fastCommitRunnable?.let { mainHandler.removeCallbacks(it) }
                if (turnResultDelivered) return
                turnResultDelivered = true
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val best = matches?.firstOrNull { it.isNotBlank() }.orEmpty().ifBlank { latestPartialText.trim() }
                latestPartialText = ""
                onPartialSpeech("")
                if (best.isNotBlank()) {
                    onSpeechResult(best)
                } else {
                    onStateChanged(AssistantState.IDLE)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                if (partial.isNotBlank()) {
                    latestPartialText = partial
                    onPartialSpeech(partial)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 190L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 140L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 150L)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
        }
        runCatching {
        silenceAllCueStreams()
        recognizer.startListening(intent)
        }.onFailure { e ->
            hardResetRecognizer()
            onStateChanged(AssistantState.IDLE)
            onSpeechError("Could not start speech listener: ${e.localizedMessage ?: "error"}")
        }
    }

    private var prevNotifVol: Int? = null
    private var prevSystemVol: Int? = null

    private fun silenceAllCueStreams() {
        if (!muteCueStreamsEnabled) return
        runCatching {
            val am = audioManager ?: return
            if (prevNotifVol == null) prevNotifVol = am.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
            if (prevSystemVol == null) prevSystemVol = am.getStreamVolume(AudioManager.STREAM_SYSTEM)
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE
            } else {
                0
            }
            am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 0, flags)
            am.setStreamVolume(AudioManager.STREAM_SYSTEM, 0, flags)
        }
    }

    private fun restoreCueStreams() {
        mainHandler.postDelayed({
            runCatching {
                val am = audioManager ?: return@runCatching
                val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE
                } else {
                    0
                }
                prevNotifVol?.let { am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, it, flags) }
                prevSystemVol?.let { am.setStreamVolume(AudioManager.STREAM_SYSTEM, it, flags) }
                prevNotifVol = null
                prevSystemVol = null
            }
        }, 350L)
    }

    fun hardResetRecognizer() {
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        } finally {
            speechRecognizer = null
            
        }
    }

    fun getBatterySummary(): String {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        return "Battery is at $pct%${if (charging) " and charging" else ""}."
    }

    fun openAnyInstalledApp(rawAppName: String): AppLaunchOutcome {
        val cleaned = rawAppName
            .replace(Regex("""^(?:the\s+app\s+|app\s+|open\s+)""", RegexOption.IGNORE_CASE), "")
            .trim()
        if (cleaned.isEmpty()) {
            return AppLaunchOutcome(false, null, "Tell me which app you want to open.")
        }

        val queryLower = cleaned.lowercase()
        if (queryLower == "camera") {
            val i = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return if (runCatching { context.startActivity(i); true }.getOrDefault(false)) {
                AppLaunchOutcome(true, "Camera", "Opening Camera.")
            } else {
                AppLaunchOutcome(false, "Camera", "Unable to open Camera.")
            }
        }
        if (queryLower == "settings") {
            val i = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return if (runCatching { context.startActivity(i); true }.getOrDefault(false)) {
                AppLaunchOutcome(true, "Settings", "Opening Settings.")
            } else {
                AppLaunchOutcome(false, "Settings", "Unable to open Settings.")
            }
        }

        val matched = resolveInstalledApp(cleaned)
        if (matched != null) {
            val (label, pkg) = matched
            val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (launchIntent != null) {
                return try {
                    context.startActivity(launchIntent)
                    AppLaunchOutcome(true, label, "Opening $label.")
                } catch (e: Exception) {
                    AppLaunchOutcome(false, label, "Could not open $label.")
                }
            }
        }

        return AppLaunchOutcome(false, null, "I couldn't find an installed app named $cleaned.")
    }

    // ---------------- App resolution & search ----------------

    private fun norm(x: String) = x.lowercase().filter { it.isLetterOrDigit() }

    private val knownPackages = mapOf(
        "chrome" to "com.android.chrome",
        "googlechrome" to "com.android.chrome",
        "youtube" to "com.google.android.youtube",
        "spotify" to "com.spotify.music",
        "whatsapp" to "com.whatsapp",
        "instagram" to "com.instagram.android",
        "maps" to "com.google.android.apps.maps",
        "googlemaps" to "com.google.android.apps.maps",
        "playstore" to "com.android.vending",
        "gmail" to "com.google.android.gm",
        "facebook" to "com.facebook.katana",
        "telegram" to "org.telegram.messenger",
        "firefox" to "org.mozilla.firefox",
        "brave" to "com.brave.browser",
        "edge" to "com.microsoft.emmx"
    )

    private val appAliases = mapOf(
        "gpay" to listOf("gpay", "googlepay"),
        "googlepay" to listOf("googlepay", "gpay"),
        "phonepay" to listOf("phonepe"),
        "yt" to listOf("youtube"),
        "youtubemusic" to listOf("youtubemusic", "ytmusic"),
        "ytmusic" to listOf("youtubemusic", "ytmusic"),
        "wa" to listOf("whatsapp"),
        "whatsappbusiness" to listOf("whatsappbusiness", "wabusiness"),
        "insta" to listOf("instagram"),
        "fb" to listOf("facebook"),
        "gmail" to listOf("gmail", "googlemail"),
        "mail" to listOf("gmail", "mail", "email"),
        "browser" to listOf("chrome", "browser", "internet"),
        "playstore" to listOf("playstore", "googleplaystore"),
        "store" to listOf("playstore", "googleplaystore")
    )

    /** Finds an installed launcher app by spoken name: (label, package) or null. */
    fun resolveInstalledApp(rawName: String): Pair<String, String>? {
        val q = norm(rawName.replace(Regex("""\s+app$""", RegexOption.IGNORE_CASE), ""))
        if (q.isEmpty()) return null

        knownPackages[q]?.let { pkg ->
            val i = context.packageManager.getLaunchIntentForPackage(pkg)
            if (i != null) {
                val label = runCatching {
                    context.packageManager.getApplicationLabel(
                        context.packageManager.getApplicationInfo(pkg, 0)
                    ).toString()
                }.getOrDefault(rawName)
                return label to pkg
            }
        }

        val targets = (appAliases[q] ?: listOf(q)).map { norm(it) }
        val mainIntent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PackageManager.MATCH_ALL else 0
        val installed = context.packageManager.queryIntentActivities(mainIntent, flags)
            .mapNotNull { info ->
                val label = info.loadLabel(context.packageManager)?.toString()?.trim().orEmpty()
                val pkg = info.activityInfo?.packageName?.trim().orEmpty()
                if (label.isNotBlank() && pkg.isNotBlank()) label to pkg else null
            }
            .distinctBy { it.second }

        return installed.firstOrNull { (l, _) -> norm(l) in targets }
            ?: installed.firstOrNull { (l, _) -> targets.any { t -> norm(l).startsWith(t) } }
            ?: installed.firstOrNull { (l, _) -> targets.any { t -> t.length >= 3 && norm(l).contains(t) } }
            ?: installed.firstOrNull { (l, _) -> targets.any { t -> norm(l).length >= 4 && t.contains(norm(l)) } }
            ?: installed.minByOrNull { (l, _) -> editDistance(q, norm(l)) }
                ?.takeIf { (l, _) -> editDistance(q, norm(l)) <= maxOf(2, q.length / 3) }
    }

    data class SearchOutcome(val ok: Boolean, val message: String)

    private val browserPackages = setOf(
        "com.android.chrome", "org.mozilla.firefox", "com.brave.browser", "com.microsoft.emmx",
        "com.opera.browser", "com.sec.android.app.sbrowser", "com.duckduckgo.mobile.android"
    )

    private val webWords = setOf("google", "web", "theweb", "internet", "online", "googlesearch")

    /** Native search deep-links for popular apps; null means "use the generic UI approach". */
    private fun nativeSearchIntent(pkg: String, query: String): Intent? {
        val enc = Uri.encode(query)
        val uri = when {
            pkg in browserPackages -> "https://www.google.com/search?q=$enc"
            pkg == "com.google.android.youtube" -> "https://www.youtube.com/results?search_query=$enc"
            pkg == "com.google.android.apps.youtube.music" -> "https://music.youtube.com/search?q=$enc"
            pkg == "com.spotify.music" -> "spotify:search:$enc"
            pkg == "com.google.android.apps.maps" -> "geo:0,0?q=$enc"
            pkg == "com.android.vending" -> "market://search?q=$enc"
            else -> return null
        }
        return Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun launcherPackage(): String? {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    }

    private fun webSearch(query: String): SearchOutcome {
        val i = Intent(Intent.ACTION_WEB_SEARCH).putExtra(android.app.SearchManager.QUERY, query)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ok = runCatching { context.startActivity(i); true }.getOrElse {
            runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=${Uri.encode(query)}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                true
            }.getOrDefault(false)
        }
        return if (ok) SearchOutcome(true, "Searching for $query.") else SearchOutcome(false, "Couldn't open a browser to search.")
    }

    /**
     * Search [query] in [appName]. With no app: search inside the app that's currently open,
     * otherwise fall back to a web search.
     */
    suspend fun searchInApp(appName: String?, query: String): SearchOutcome {
        val a11y = com.riya.assistant.service.NexaAccessibilityService.instance

        if (appName != null && norm(appName) !in webWords) {
            val app = resolveInstalledApp(appName)
                ?: return SearchOutcome(false, "I couldn't find an installed app named $appName.")
            val (label, pkg) = app

            nativeSearchIntent(pkg, query)?.let { i ->
                if (runCatching { context.startActivity(i); true }.getOrDefault(false)) {
                    return SearchOutcome(true, "Searching $label for $query.")
                }
            }

            // Generic path: open the app, then type into its search box.
            val launch = context.packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ?: return SearchOutcome(false, "Could not open $label.")
            if (!runCatching { context.startActivity(launch); true }.getOrDefault(false)) {
                return SearchOutcome(false, "Could not open $label.")
            }
            if (a11y == null) {
                return SearchOutcome(false, "Opened $label. Enable Meghna Accessibility so I can type the search for you.")
            }
            kotlinx.coroutines.delay(1200)
            val done = a11y.searchInCurrentApp(query)
            return if (done) SearchOutcome(true, "Searching $label for $query.")
            else SearchOutcome(false, "Opened $label but couldn't find its search box.")
        }

        // No app named: use the app that's open right now (except Nexa and the home screen).
        if (appName == null && a11y != null) {
            val pkg = a11y.rootInActiveWindow?.packageName?.toString()
            if (pkg != null && pkg != context.packageName && pkg != launcherPackage()) {
                nativeSearchIntent(pkg, query)?.let { i ->
                    if (runCatching { context.startActivity(i); true }.getOrDefault(false)) {
                        return SearchOutcome(true, "Searching for $query.")
                    }
                }
                if (a11y.searchInCurrentApp(query)) return SearchOutcome(true, "Searching for $query.")
            }
        }
        return webSearch(query)
    }


    fun searchDeviceContacts(query: String): List<ContactCandidate> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }

        val results = linkedMapOf<String, ContactCandidate>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val selection = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"
        val args = arrayOf("%$q%")

        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            selection,
            args,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
        )?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext()) {
                val name = if (nameIdx >= 0) cursor.getString(nameIdx)?.trim().orEmpty() else ""
                val num = if (numIdx >= 0) cursor.getString(numIdx)?.filter { it.isDigit() || it == '+' }.orEmpty() else ""
                if (name.isNotBlank() && num.isNotBlank()) {
                    results.putIfAbsent("${name.lowercase()}|$num", ContactCandidate(name, num))
                }
            }
        }
        return results.values.take(6)
    }

    fun resolveCallerDisplayOrDigits(incomingNumber: String?): Pair<String, String> {
        val cleanNumber = incomingNumber?.filter { it.isDigit() || it == '+' }.orEmpty()
        if (cleanNumber.isBlank()) {
            return "Unknown Caller" to "Incoming call from an unknown number."
        }

        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(cleanNumber))
            val name = context.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.trim() else null
            }
            if (!name.isNullOrBlank()) {
                return name to "Incoming call from $name."
            }
        }

        val spokenDigits = cleanNumber.toCharArray().joinToString(" ")
        return cleanNumber to "Incoming call from $spokenDigits."
    }

    fun placeDirectOrDialCall(phoneNumber: String): CallLaunchResult {
        val cleaned = phoneNumber.filter { it.isDigit() || it == '+' }
        if (cleaned.isEmpty()) return CallLaunchResult.FAILED

        val telUri = Uri.parse("tel:$cleaned")
        val hasCallPerm = ContextCompat.checkSelfPermission(context, android.Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED

        if (hasCallPerm) {
            val directIntent = Intent(Intent.ACTION_CALL, telUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(directIntent); true }.getOrDefault(false)) {
                return CallLaunchResult.DIRECT_CALL_STARTED
            }
        }

        val dialIntent = Intent(Intent.ACTION_DIAL, telUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (runCatching { context.startActivity(dialIntent); true }.getOrDefault(false)) {
            CallLaunchResult.OPENED_DIALER_FALLBACK
        } else {
            CallLaunchResult.FAILED
        }
    }

    fun openWhatsAppChatForNumber(rawPhone: String, message: String? = null): Boolean {
        val digits = rawPhone.filter { it.isDigit() }
        if (digits.isEmpty()) return false

        val normalizedPhone = if (digits.length == 10) "91$digits" else digits
        val queryText = message?.takeIf { it.isNotBlank() }?.let { "?text=${Uri.encode(it)}" }.orEmpty()
        val uri = Uri.parse("https://wa.me/$normalizedPhone$queryText")

        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.whatsapp")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return runCatching {
            context.startActivity(intent)
            true
        }.getOrElse {
            val fallback = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(fallback); true }.getOrDefault(false)
        }
    }

    fun launchWhatsAppMessageOrChat(phoneOrText: String, message: String?): Boolean {
        val digits = phoneOrText.filter { it.isDigit() }
        val uri = if (digits.length >= 7) {
            Uri.parse("https://wa.me/$digits?text=${Uri.encode(message.orEmpty())}")
        } else {
            Uri.parse("https://api.whatsapp.com/send?text=${Uri.encode(message ?: phoneOrText)}")
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent); true }.getOrDefault(false)
    }

    fun launchUpiChooser(recipient: String, amount: String, preferredApp: String): Boolean {
        val uri = Uri.parse(
            "upi://pay?pa=${Uri.encode(recipient)}&pn=${Uri.encode(recipient)}&am=${Uri.encode(amount)}&cu=INR"
        )
        val baseIntent = Intent(Intent.ACTION_VIEW, uri)
        val targetPkg = when (preferredApp.lowercase()) {
            "phonepe" -> "com.phonepe.app"
            "google pay", "gpay" -> "com.google.android.apps.nbu.paisa.user"
            "paytm" -> "net.one97.paytm"
            "bhim" -> "in.org.npci.upiapp"
            else -> null
        }
        val intentToStart = if (targetPkg != null && context.packageManager.getLaunchIntentForPackage(targetPkg) != null) {
            baseIntent.setPackage(targetPkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent.createChooser(baseIntent, "Authorize UPI Payment").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intentToStart)
            true
        }.getOrElse {
            mainHandler.post {
                runCatching {
                    Toast.makeText(context, "No UPI app available to handle payment intent.", Toast.LENGTH_SHORT).show()
                }
            }
            false
        }
    }

    @Suppress("DEPRECATION")
    fun wakeAndRequestUnlock(activity: Activity?): ScreenUnlockResult {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                PowerManager.ACQUIRE_CAUSES_WAKEUP or
                PowerManager.ON_AFTER_RELEASE,
            "nexa:wake_screen"
        )
        runCatching { wakeLock.acquire(3_000L) }

        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!km.isKeyguardLocked) {
            return ScreenUnlockResult.UNLOCKED_OR_DISMISSED
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && activity != null) {
            km.requestDismissKeyguard(activity, null)
            return if (!km.isDeviceLocked) {
                ScreenUnlockResult.UNLOCKED_OR_DISMISSED
            } else {
                ScreenUnlockResult.PROMPTED_SYSTEM_KEYGUARD
            }
        }
        return ScreenUnlockResult.PROMPTED_SYSTEM_KEYGUARD
    }

    private fun editDistance(a: String, b: String): Int {
        val dp = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) dp[i][0] = i
        for (j in 0..b.length) dp[0][j] = j
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[i][j] = minOf(dp[i - 1][j] + 1, dp[i][j - 1] + 1, dp[i - 1][j - 1] + cost)
            }
        }
        return dp[a.length][b.length]
    }

    fun destroy() {
        hardResetRecognizer()
        releaseSpeechAudioFocus()
        tts?.stop()
        tts?.shutdown()
    }
}
