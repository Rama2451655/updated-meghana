package com.riya.assistant.ai

import com.riya.assistant.core.model.AiEngineMode
import com.riya.assistant.core.model.RiyaSettings
import com.riya.assistant.core.model.SavedContactEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.random.Random

sealed class WakeMatchResult {
    data class WakeOnly(val matchedPhrase: String) : WakeMatchResult()
    data class WakeWithCommand(val matchedPhrase: String, val command: String) : WakeMatchResult()
    object NoWakePhrase : WakeMatchResult()
}

sealed class CommandIntent {
    object LockPhone : CommandIntent()
    object TakeScreenshot : CommandIntent()
    data class SplitScreen(val app1: String?, val app2: String?) : CommandIntent()
    data class UnlockPhone(val spokenPassphrase: String?) : CommandIntent()
    object AnswerIncomingCall : CommandIntent()
    object RejectIncomingCall : CommandIntent()
    data class DictateText(val sentence: String) : CommandIntent()
    object ClearTypedText : CommandIntent()
    object SendActiveMessage : CommandIntent()
    data class SwitchLanguage(val languageTag: String) : CommandIntent()
    object NavigateHome : CommandIntent()
    object NavigateBack : CommandIntent()
    data class AddNote(val content: String, val listName: String = "notes") : CommandIntent()
    data class AddReminder(val content: String, val minutesFromNow: Long = 10L) : CommandIntent()
    data class SetTimer(val seconds: Long, val label: String) : CommandIntent()
    data class SetAlarm(val hour24: Int, val minute: Int, val label: String) : CommandIntent()
    data class Calculate(val expression: String) : CommandIntent()
    data class ConvertUnit(val value: Double, val fromUnit: String, val toUnit: String) : CommandIntent()
    data class CoinOrDice(val isCoin: Boolean, val sides: Int = 6) : CommandIntent()
    data class RandomNumber(val min: Int, val max: Int) : CommandIntent()
    object BatteryCheck : CommandIntent()
    data class WeatherCheck(val city: String) : CommandIntent()
    data class CallContact(val query: String) : CommandIntent()
    data class WhatsAppAction(val contactOrPhone: String, val message: String?, val isVideo: Boolean) : CommandIntent()
    data class UpiPayment(val recipient: String, val amount: String, val appName: String) : CommandIntent()
    /** command: next | previous | play | pause | toggle. target: media | reel | any. */
    data class MediaAction(val command: String, val target: String = "any") : CommandIntent()
    data class OpenApp(val appName: String) : CommandIntent()
    /** appName == null: search in the app that is open now (or the web). rawQuery is the unparsed text. */
    data class SearchInApp(val query: String, val appName: String?, val rawQuery: String = query) : CommandIntent()
    data class SaveContact(val name: String, val phone: String) : CommandIntent()
    data class AiPrompt(val text: String) : CommandIntent()
}

data class AiReply(
    val text: String,
    val engineUsed: String
)

class AiEngineRouter {

    fun matchWakePhrase(rawUtterance: String, settings: RiyaSettings): WakeMatchResult {
        val cleaned = NexaLanguage.normalize(rawUtterance).trim()
        if (cleaned.isEmpty()) return WakeMatchResult.NoWakePhrase

        // Explicitly reject media/navigation command words like "next" from ever waking as "nexa"
        val firstWord = cleaned.lowercase().removePrefix("hey ").removePrefix("ok ").removePrefix("okay ").removePrefix("hi ").trim().split(Regex("\\s+")).firstOrNull().orEmpty()
        if (firstWord == "next" || firstWord == "nextsong" || firstWord == "previous") {
            return WakeMatchResult.NoWakePhrase
        }

        val pattern = WakeVariantGenerator.buildDynamicWakeRegex(settings)
        val spokenName = settings.assistantName.ifBlank { "Meghna" }
        val match = pattern.find(cleaned)
        if (match == null) {
            // Mispronounced / misheard name ("magna", "megna", "meg na", "maghna" ...)
            val fuzzyRemainder = WakeFuzzy.matchLeadingName(cleaned, spokenName)
                ?: return WakeMatchResult.NoWakePhrase
            return if (fuzzyRemainder.isEmpty()) WakeMatchResult.WakeOnly(spokenName)
            else WakeMatchResult.WakeWithCommand(spokenName, fuzzyRemainder)
        }
        val remainder = match.groupValues.lastOrNull()?.trim().orEmpty()
        return if (remainder.isEmpty()) {
            WakeMatchResult.WakeOnly(spokenName)
        } else {
            WakeMatchResult.WakeWithCommand(spokenName, remainder)
        }
    }

    fun splitCompoundCommands(rawInput: String): List<String> {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.lowercase().contains("between ") && trimmed.lowercase().contains(" and ")) {
            return listOf(trimmed)
        }
        val parts = trimmed.split(
            Regex(
                """\s+(?:and then|then|and)\s+(?=(?:note|take a note|add to shopping|remind me|set a timer|set an alarm|call |whatsapp |pay |send|open |play |pause |next|previous|calculate |convert |flip a coin|roll a dice|weather|lock|unlock))""",
                RegexOption.IGNORE_CASE
            )
        ).map { it.trim() }.filter { it.isNotEmpty() }
        return if (parts.isEmpty()) listOf(trimmed) else parts
    }

    fun parseIntent(rawInput: String, settings: RiyaSettings): CommandIntent {
        val cleanLower = rawInput.lowercase().replace(Regex("""^(?:hey|ok|okay)\s+(?:meghna|meghana|nexa)[,:\s]*"""), "").trim()
        if (cleanLower.contains("take screenshot") || cleanLower.contains("screen shot") || cleanLower == "screenshot" || cleanLower.contains("capture screen")) {
            return CommandIntent.TakeScreenshot
        }
        if (cleanLower.contains("split screen") || cleanLower.contains("splitscreen") || cleanLower.contains("multi window") || cleanLower.contains("multiwindow")) {
            val pairMatch = Regex("""(?:split\s*screen|splitscreen|multi\s*window)\s+(?:with\s+)?(.+?)\s+(?:and|with|\+|/)\s+(.+)$""").find(cleanLower)
            if (pairMatch != null) {
                val a1 = pairMatch.groupValues[1].trim().takeIf { it.isNotBlank() }
                val a2 = pairMatch.groupValues[2].trim().takeIf { it.isNotBlank() }
                return CommandIntent.SplitScreen(a1, a2)
            }
            return CommandIntent.SplitScreen(null, null)
        }

        val text = NexaLanguage.normalize(rawInput).trim()
        val lower = text.lowercase()

        // 0. "let's continue in English" / "telugu lo matladu"
        NexaLanguage.parseSwitch(lower)?.let { return CommandIntent.SwitchLanguage(it) }

        // 1. Navigation commands
        NavigationCommandParser.parse(lower)?.let { return it }

        // 2. Screen Lock & Unlock
        if (lower in setOf("lock", "lock phone", "lock screen", "lock them", "lock my phone")) {
            return CommandIntent.LockPhone
        }
        if (lower == "open lock" || lower.startsWith("open lock ") || lower == "unlock" || lower.startsWith("unlock ") || lower.contains("unlock phone") || lower.contains("unlock my phone") || lower.contains("open the lock")) {
            val pass = text.replace(
                Regex("""^(?:open lock|unlock)(?:\s+(?:phone|screen|them|with))?\s*""", RegexOption.IGNORE_CASE),
                ""
            ).trim()
            return CommandIntent.UnlockPhone(pass.ifBlank { null })
        }

        // 3. Incoming Call Answer / Reject
        if (lower in setOf("answer call", "accept call", "answer the call", "pick up", "pick up call")) {
            return CommandIntent.AnswerIncomingCall
        }
        if (lower in setOf("reject call", "decline call", "reject the call", "ignore call", "cut call")) {
            return CommandIntent.RejectIncomingCall
        }

        // 4. Continuous Dictation & Send
        if (lower in setOf("start typing", "start dictation", "dictation mode", "voice typing")) {
            return CommandIntent.DictateText("")
        }
        if (lower in setOf("send", "send it", "send message", "send now", "submit")) {
            return CommandIntent.SendActiveMessage
        }
        if (lower in setOf("clear text", "delete text", "erase text")) {
            return CommandIntent.ClearTypedText
        }
        if (lower.startsWith("type ") || lower.startsWith("write ") || lower.startsWith("dictate ")) {
            val sentence = text.replace(Regex("""^(type|write|dictate)\s+""", RegexOption.IGNORE_CASE), "").trim()
            return CommandIntent.DictateText(sentence)
        }

        // 5. Save contact
        Regex("""save contact\s+(.+?)\s+(?:number|phone)\s+([+\d\s()-]{5,})""", RegexOption.IGNORE_CASE)
            .find(text)?.let {
                return CommandIntent.SaveContact(it.groupValues[1].trim(), it.groupValues[2].trim())
            }

        // 6. UPI Payment
        Regex("""(?:pay|send)\s+(?:rs\.?|inr|₹)?\s*(\d+(?:\.\d{1,2})?)\s+(?:to\s+)?([a-zA-Z0-9 ._-]+?)(?:\s+(?:on|via|using)\s+(phonepe|phone pay|google pay|gpay|g pay|paytm|bhim))?$""", RegexOption.IGNORE_CASE)
            .find(text)?.let { m ->
                val amt = m.groupValues[1].trim()
                val rec = m.groupValues[2].trim()
                val rawApp = m.groupValues[3].trim()
                val app = when (rawApp.lowercase()) {
                    "phonepe", "phone pay" -> "PhonePe"
                    "google pay", "gpay", "g pay" -> "Google Pay"
                    "paytm" -> "Paytm"
                    "bhim" -> "BHIM"
                    else -> settings.preferredUpiApp
                }
                return CommandIntent.UpiPayment(rec, amt, app)
            }

        // 6b. Search in any app ("search cats", "search cats on youtube", "open chrome and search cats")
        SearchCommandParser.parse(text)?.let { return it }

        // 7. WhatsApp (supports "whatsapp vinod" AND "open whatsapp vinod")
        val waPrefixMatch = Regex("""^(?:open\s+)?whatsapp\b\s*(.*)$""", RegexOption.IGNORE_CASE).find(text)
        if (waPrefixMatch != null) {
            val rest = waPrefixMatch.groupValues[1].trim()
            if (rest.isEmpty()) {
                return CommandIntent.OpenApp("WhatsApp")
            }
            val videoMatch = Regex("""^video\s+call\s+(.+)""", RegexOption.IGNORE_CASE).find(rest)
            if (videoMatch != null) {
                return CommandIntent.WhatsAppAction(videoMatch.groupValues[1].trim(), null, isVideo = true)
            }
            val msgMatch = Regex("""^(.+?)\s+(?:saying|message)\s+(.+)""", RegexOption.IGNORE_CASE).find(rest)
            if (msgMatch != null) {
                return CommandIntent.WhatsAppAction(msgMatch.groupValues[1].trim(), msgMatch.groupValues[2].trim(), isVideo = false)
            }
            val target = rest.removePrefix("chat with ").removePrefix("to ").trim()
            return CommandIntent.WhatsAppAction(target, null, isVideo = false)
        }

        // 8. Phone Call
        if (lower.startsWith("call ")) {
            return CommandIntent.CallContact(text.removePrefix("call ").trim())
        }

        // 9. Media: next / previous / play / pause (songs, videos, reels, shorts)
        MediaCommandParser.parse(lower)?.let { return it }

        // 10. Timers, Alarms, Notes, Shopping List & Reminders
        Regex("""set\s+(?:a\s+)?timer\s+(?:for\s+)?(\d+)\s*(second|seconds|sec|s|minute|minutes|min|m|hour|hours|hr|h)\b(?:\s+(.+))?""", RegexOption.IGNORE_CASE)
            .find(text)?.let { m ->
                val qty = m.groupValues[1].toLong()
                val unit = m.groupValues[2].lowercase()
                val label = m.groupValues[3].trim().ifBlank { "$qty $unit timer" }
                val secs = when {
                    unit.startsWith("h") -> qty * 3600L
                    unit.startsWith("m") -> qty * 60L
                    else -> qty
                }
                return CommandIntent.SetTimer(secs, label)
            }

        Regex("""set\s+(?:an\s+)?alarm\s+(?:for\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm)?(?:\s+(.+))?""", RegexOption.IGNORE_CASE)
            .find(text)?.let { m ->
                var hour = m.groupValues[1].toInt().coerceIn(0, 23)
                val minute = m.groupValues[2].ifBlank { "0" }.toInt().coerceIn(0, 59)
                val meridiem = m.groupValues[3].lowercase()
                if (meridiem == "pm" && hour < 12) hour += 12
                if (meridiem == "am" && hour == 12) hour = 0
                val label = m.groupValues[4].trim().ifBlank { "Alarm" }
                return CommandIntent.SetAlarm(hour, minute, label)
            }

        Regex("""add\s+(.+?)\s+to\s+(?:my\s+)?shopping\s+list""", RegexOption.IGNORE_CASE)
            .find(text)?.let {
                return CommandIntent.AddNote(it.groupValues[1].trim(), listName = "shopping")
            }

        if (lower.startsWith("take a note ") || lower.startsWith("note ")) {
            val body = text.replace(Regex("""^(take a note|note)\s+""", RegexOption.IGNORE_CASE), "").trim()
            if (body.isNotEmpty()) return CommandIntent.AddNote(body, listName = "note")
        }

        if (lower.startsWith("remind me to ")) {
            val mins = Regex("""in\s+(\d+)\s+min""", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 10L
            val task = text.removePrefix("remind me to ").replace(Regex("""\s+in\s+\d+\s+min.*""", RegexOption.IGNORE_CASE), "").trim()
            return CommandIntent.AddReminder(task, mins)
        }

        // 11. Utilities
        if (lower.contains("flip a coin") || lower.contains("toss a coin")) return CommandIntent.CoinOrDice(isCoin = true)
        if (lower.contains("roll a dice") || lower.contains("roll dice")) return CommandIntent.CoinOrDice(isCoin = false, sides = 6)

        Regex("""random number between\s+(-?\d+)\s+and\s+(-?\d+)""", RegexOption.IGNORE_CASE)
            .find(text)?.let {
                val a = it.groupValues[1].toInt()
                val b = it.groupValues[2].toInt()
                return CommandIntent.RandomNumber(minOf(a, b), maxOf(a, b))
            }

        if (lower.contains("battery") || lower.contains("charge level")) return CommandIntent.BatteryCheck

        Regex("""convert\s+(-?\d+(?:\.\d+)?)\s*([a-zA-Z°]+)\s+(?:to|in)\s+([a-zA-Z°]+)""", RegexOption.IGNORE_CASE)
            .find(text)?.let {
                return CommandIntent.ConvertUnit(
                    value = it.groupValues[1].toDouble(),
                    fromUnit = it.groupValues[2].lowercase(),
                    toUnit = it.groupValues[3].lowercase()
                )
            }

        if (lower.startsWith("calculate ") || Regex("""^\s*[\d\s+\-*/().%]+\s*$""").matches(text)) {
            return CommandIntent.Calculate(text.removePrefix("calculate ").trim())
        }

        if (lower.contains("weather")) {
            val city = Regex("""weather\s+(?:in|at|for)\s+([a-zA-Z\s]+)""", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.get(1)?.trim() ?: settings.defaultCity
            return CommandIntent.WeatherCheck(city)
        }

        // 12. Open ANY installed app ("open chrome", "launch chrome", "start chrome")
        Regex("""^(?:please\s+)?(?:open|launch)\s+(?:the\s+)?(.+?)(?:\s+app)?(?:\s+please)?$""", RegexOption.IGNORE_CASE)
            .find(text.trim().trimEnd('.', '!', '?'))?.let { m ->
                val appTarget = m.groupValues[1].trim()
                if (appTarget.isNotEmpty()) return CommandIntent.OpenApp(appTarget)
            }
        if (lower.startsWith("open ")) {
            val appTarget = text.substring(5).trim()
            if (appTarget.isNotEmpty()) return CommandIntent.OpenApp(appTarget)
        }

        return CommandIntent.AiPrompt(text)
    }

    fun evaluateSimpleMath(expr: String): Double? {
        val cleaned = expr.replace("×", "*").replace("÷", "/").trim()
        if (!Regex("""^[0-9+\-*/().\s]+$""").matches(cleaned)) return null
        return try {
            val parser = object {
                var pos = 0
                fun parse(): Double {
                    val v = parseExpr()
                    skipWs()
                    if (pos != cleaned.length) throw IllegalArgumentException("Unexpected char")
                    return v
                }
                fun skipWs() { while (pos < cleaned.length && cleaned[pos].isWhitespace()) pos++ }
                fun parseExpr(): Double {
                    var value = parseTerm()
                    while (true) {
                        skipWs()
                        if (pos >= cleaned.length) break
                        val op = cleaned[pos]
                        if (op == '+' || op == '-') {
                            pos++
                            val rhs = parseTerm()
                            value = if (op == '+') value + rhs else value - rhs
                        } else break
                    }
                    return value
                }
                fun parseTerm(): Double {
                    var value = parseFactor()
                    while (true) {
                        skipWs()
                        if (pos >= cleaned.length) break
                        val op = cleaned[pos]
                        if (op == '*' || op == '/') {
                            pos++
                            val rhs = parseFactor()
                            value = if (op == '*') value * rhs else {
                                if (rhs == 0.0) throw ArithmeticException("Division by zero")
                                value / rhs
                            }
                        } else break
                    }
                    return value
                }
                fun parseFactor(): Double {
                    skipWs()
                    if (pos < cleaned.length && (cleaned[pos] == '+' || cleaned[pos] == '-')) {
                        val sign = if (cleaned[pos] == '-') -1.0 else 1.0
                        pos++
                        return sign * parseFactor()
                    }
                    if (pos < cleaned.length && cleaned[pos] == '(') {
                        pos++
                        val inside = parseExpr()
                        skipWs()
                        if (pos >= cleaned.length || cleaned[pos] != ')') throw IllegalArgumentException("Missing )")
                        pos++
                        return inside
                    }
                    val start = pos
                    while (pos < cleaned.length && (cleaned[pos].isDigit() || cleaned[pos] == '.')) pos++
                    if (start == pos) throw IllegalArgumentException("Expected number")
                    return cleaned.substring(start, pos).toDouble()
                }
            }
            parser.parse()
        } catch (_: Exception) {
            null
        }
    }

    fun convertUnit(value: Double, from: String, to: String): String? {
        return when {
            from in setOf("km", "kilometer", "kilometers") && to in setOf("mi", "mile", "miles") ->
                "%.2f km is %.2f miles".format(value, value * 0.621371)
            from in setOf("mi", "mile", "miles") && to in setOf("km", "kilometer", "kilometers") ->
                "%.2f miles is %.2f km".format(value, value * 1.60934)
            from in setOf("kg", "kilogram", "kilograms") && to in setOf("lb", "lbs", "pound", "pounds") ->
                "%.2f kg is %.2f lbs".format(value, value * 2.20462)
            from in setOf("c", "°c", "celsius") && to in setOf("f", "°f", "fahrenheit") ->
                "%.1f°C is %.1f°F".format(value, (value * 9.0 / 5.0) + 32.0)
            from in setOf("f", "°f", "fahrenheit") && to in setOf("c", "°c", "celsius") ->
                "%.1f°F is %.1f°C".format(value, (value - 32.0) * 5.0 / 9.0)
            else -> null
        }
    }

    suspend fun fetchWeather(city: String): String = withContext(Dispatchers.IO) {
        try {
            val encodedCity = URLEncoder.encode(city, "UTF-8")
            val geoUrl = URL("https://geocoding-api.open-meteo.com/v1/search?count=1&name=$encodedCity")
            val geoJson = JSONObject(readUrl(geoUrl))
            val results = geoJson.optJSONArray("results")
            if (results == null || results.length() == 0) {
                return@withContext "I couldn't find weather data for $city."
            }
            val first = results.getJSONObject(0)
            val lat = first.getDouble("latitude")
            val lon = first.getDouble("longitude")
            val resolvedName = first.optString("name", city)
            val forecastUrl = URL(
                "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,wind_speed_10m&timezone=auto"
            )
            val fJson = JSONObject(readUrl(forecastUrl))
            val current = fJson.optJSONObject("current")
            val temp = current?.optDouble("temperature_2m") ?: Double.NaN
            val wind = current?.optDouble("wind_speed_10m") ?: Double.NaN
            "In $resolvedName, it's currently ${"%.1f".format(temp)}°C with wind at ${"%.1f".format(wind)} km/h."
        } catch (e: Exception) {
            "Weather lookup failed: ${e.localizedMessage ?: "network unavailable"}."
        }
    }

    suspend fun generateResponse(
        prompt: String,
        apiKey: String,
        settings: RiyaSettings,
        historyPairs: List<Pair<String, String>>
    ): AiReply = withContext(Dispatchers.IO) {
        val instantLocal = tryInstantLocalAnswer(prompt, settings)
        if (instantLocal != null) {
            return@withContext AiReply(instantLocal, "Meghna Instant")
        }

        val useCloud = when (settings.engineMode) {
            AiEngineMode.QWEN_OFFLINE -> false
            AiEngineMode.GEMINI_CLOUD, AiEngineMode.GEMINI_LIVE -> true
            AiEngineMode.AUTO_HYBRID -> apiKey.isNotBlank()
        }

        if (useCloud && apiKey.isNotBlank()) {
            try {
                val replyText = callGeminiRest(prompt, apiKey, settings, historyPairs)
                val engineLabel = if (settings.engineMode == AiEngineMode.GEMINI_LIVE) {
                    "Gemini Live (${settings.geminiModel})"
                } else {
                    "Gemini (${settings.geminiModel})"
                }
                return@withContext AiReply(replyText, engineLabel)
            } catch (e: Exception) {
                val fallback = qwenOfflineFallback(prompt, settings)
                return@withContext AiReply(
                    text = "$fallback (Offline fallback used because Gemini returned: ${e.message ?: "error"}.)",
                    engineUsed = "Qwen Offline (Fallback)"
                )
            }
        }

        AiReply(
            text = qwenOfflineFallback(prompt, settings),
            engineUsed = "Qwen Offline"
        )
    }

    private fun tryInstantLocalAnswer(prompt: String, settings: RiyaSettings): String? {
        val p = prompt.trim().lowercase().replace(Regex("[?.!,]+$"), "").trim()
        val cal = java.util.Calendar.getInstance()
        return when {
            p in setOf("hi", "hello", "hey", "namaste", "good morning", "good afternoon", "good evening") ->
                "Hmm! Tell me ${settings.ownerName}."
            p.contains("your name") || p.contains("who are you") ->
                "I'm ${settings.assistantName}, your personal voice assistant."
            p == "time" || p.contains("what time") || p.contains("current time") || p.contains("time now") -> {
                val fmt = java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault())
                "It's ${fmt.format(cal.time)}."
            }
            p == "date" || p.contains("today's date") || p.contains("what is the date") || p.contains("what date") -> {
                val fmt = java.text.SimpleDateFormat("EEEE, MMMM d, yyyy", java.util.Locale.getDefault())
                "Today is ${fmt.format(cal.time)}."
            }
            p.contains("what day") || p == "day" -> {
                val fmt = java.text.SimpleDateFormat("EEEE", java.util.Locale.getDefault())
                "Today is ${fmt.format(cal.time)}."
            }
            else -> null
        }
    }

    private fun qwenOfflineFallback(prompt: String, settings: RiyaSettings): String {
        val p = prompt.lowercase()
        return when {
            p.contains("who are you") || p.contains("your name") ->
                "I'm ${settings.assistantName}, your Android voice assistant. You can call me ${settings.assistantName}, Hey ${settings.assistantName}, or Ok ${settings.assistantName}."
            Regex("""\b(hello|hi|hey|nexa)\b""").containsMatchIn(p) ->
                "Hmm, vintunna cheppu rama"
            else ->
                "Qwen Offline mode is active for \"$prompt\". Add a Gemini API key in Settings for cloud answers and live web search."
        }
    }

    private fun callGeminiRest(
        prompt: String,
        apiKey: String,
        settings: RiyaSettings,
        historyPairs: List<Pair<String, String>>
    ): String {
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/${settings.geminiModel}:generateContent?key=${URLEncoder.encode(apiKey, "UTF-8")}"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            connectTimeout = 3_500
            readTimeout = 8_000
            doOutput = true
        }

        val contentsArray = JSONArray()
        historyPairs.takeLast(10).forEach { (role, msg) ->
            contentsArray.put(
                JSONObject()
                    .put("role", if (role == "user") "user" else "model")
                    .put("parts", JSONArray().put(JSONObject().put("text", msg)))
            )
        }
        contentsArray.put(
            JSONObject()
                .put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", prompt)))
        )

        val payload = JSONObject()
            .put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(
                        JSONObject().put(
                            "text",
                            "You are ${settings.assistantName}, an ultra-fast, natural Android voice assistant for ${settings.ownerName}. Reply immediately in 1 to 2 short, direct plain spoken sentences with zero markdown or filler. ${if (NexaLanguage.isTelugu(settings.languageTag)) "Reply in Telugu (Telugu script) unless the user is clearly speaking English." else "Reply in English."}"
                        )
                    )
                )
            )
            .put("contents", contentsArray)
            .put(
                "generationConfig",
                JSONObject().apply {
                    put("temperature", 0.4)
                    put("maxOutputTokens", 150)
                    if (settings.geminiModel.contains("2.5")) {
                        put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                    }
                }
            )

        val looksTimeSensitive = Regex(
            """\b(released|latest|recent|today|current|movie|movies|theater|theatres|news|score|price|who won|when is)\b""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(prompt)
        if (looksTimeSensitive) {
            payload.put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        }

        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
            writer.write(payload.toString())
            writer.flush()
        }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
        conn.disconnect()

        if (code !in 200..299) {
            val errMsg = JSONObject(body).optJSONObject("error")?.optString("message") ?: "HTTP $code"
            throw IllegalStateException(errMsg)
        }

        val candidates = JSONObject(body).optJSONArray("candidates")
        val parts = candidates?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
        val text = parts?.optJSONObject(0)?.optString("text")?.trim()
        return if (text.isNullOrBlank()) "Done." else text
    }

    private fun readUrl(url: URL): String {
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 10_000
        }
        return BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            .also { conn.disconnect() }
    }

    fun rollCoinOrDice(isCoin: Boolean, sides: Int): String =
        if (isCoin) {
            if (Random.nextBoolean()) "Heads." else "Tails."
        } else {
            "You rolled a ${Random.nextInt(1, sides + 1)}."
        }

    fun randomBetween(min: Int, max: Int): String =
        "Random number between $min and $max: ${Random.nextInt(min, max + 1)}."

    fun fuzzyContactMatch(query: String, contacts: List<SavedContactEntity>): SavedContactEntity? {
        val q = query.lowercase().trim()
        if (q.isEmpty()) return null
        contacts.firstOrNull { it.displayName.lowercase() == q }?.let { return it }
        contacts.firstOrNull { it.displayName.lowercase().contains(q) || q.contains(it.displayName.lowercase()) }?.let { return it }
        return contacts.minByOrNull { levenshtein(q, it.displayName.lowercase()) }
            ?.takeIf { levenshtein(q, it.displayName.lowercase()) <= maxOf(2, q.length / 2) }
    }

    private fun levenshtein(a: String, b: String): Int {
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
}


/** Pure-Kotlin parser so it can be unit-tested without Android. */
object MediaCommandParser {
    private val wakePrefix = Regex("""^(?:(?:hey|ok|okay)\s+)?(?:nexa|riya)\b[,\s]*""")
    private val skipRe = Regex(
        """^(?:please\s+)?(?:(?:go\s+to|play|skip\s+to|switch\s+to|move\s+to|jump\s+to|put\s+on)\s+)?(?:the\s+)?""" +
            """(next|previous|prev|skip)(?:\s+(?:this\s+)?(song|songs|track|video|reel|reels|short|shorts|one|audio))?(?:\s+please)?$"""
    )
    private val playRe = Regex(
        """^(?:please\s+)?(play|resume|continue|pause|stop|play\s*/?\s*pause|toggle)""" +
            """(?:\s+(?:the\s+)?(music|song|songs|video|audio|playback|track))?(?:\s+please)?$"""
    )

    fun parse(input: String): CommandIntent.MediaAction? {
        val t = wakePrefix.replace(input.lowercase().trim(), "")
            .replace(Regex("""[.,!?]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (t.isEmpty()) return null

        skipRe.matchEntire(t)?.let { m ->
            val cmd = if (m.groupValues[1] == "prev" || m.groupValues[1] == "previous") "previous" else "next"
            val noun = m.groupValues[2]
            val target = when {
                noun.startsWith("reel") || noun.startsWith("short") -> "reel"
                noun == "song" || noun == "songs" || noun == "track" || noun == "audio" -> "media"
                else -> "any"
            }
            return CommandIntent.MediaAction(cmd, target)
        }
        playRe.matchEntire(t)?.let { m ->
            val w = m.groupValues[1]
            // Bare "stop" is too ambiguous; require a media noun.
            if (w == "stop" && m.groupValues[2].isEmpty()) return null
            val cmd = when {
                w == "play" || w == "resume" || w == "continue" -> "play"
                w == "pause" || w == "stop" -> "pause"
                else -> "toggle"
            }
            return CommandIntent.MediaAction(cmd, "media")
        }
        return null
    }
}


object NavigationCommandParser {
    private val back = Regex("""^(?:please\s+)?(?:go\s+back|back|press\s+back|navigate\s+back|back\s+button|press\s+the\s+back\s+button|come\s+back|go\s+to\s+back|go\s+one\s+step\s+back)(?:\s+please)?$""")
    private val home = Regex("""^(?:please\s+)?(?:go\s+home|home|go\s+to\s+home|go\s+to\s+home\s+screen|home\s+screen|open\s+home|open\s+home\s+screen|press\s+home|take\s+me\s+home|show\s+home\s+screen)(?:\s+please)?$""")

    fun parse(lower: String): CommandIntent? {
        val t = lower.replace(Regex("""[.,!?]+"""), " ").replace(Regex("""\s+"""), " ").trim()
        if (back.matches(t)) return CommandIntent.NavigateBack
        if (home.matches(t)) return CommandIntent.NavigateHome
        return null
    }
}

object SearchCommandParser {
    private val webTail = Regex("""^(?:the\s+)?(?:web|internet|google)\s+for\s+""")
    private val verb = """(?:search|find|look\s+up|look\s+for|google)"""
    private val openThenSearch = Regex("""^(?:open|launch|start)\s+(.+?)\s+(?:and\s+then|then|and)\s+$verb(?:\s+for)?\s+(.+)$""")
    private val searchQueryInApp = Regex("""^(?:search|look\s+up|find)(?:\s+for)?\s+(.+?)\s+(?:in|on|using|with|inside)\s+(?:the\s+)?(.+)$""")
    private val searchAppFor = Regex("""^search\s+(?!for\b)(\S+(?:\s\S+)?)\s+for\s+(.+)$""")
    private val appSearch = Regex("""^(\S+(?:\s\S+)?)\s+search(?:\s+for)?\s+(.+)$""")
    private val plain = Regex("""^(?:search|google|look\s+up)(?:\s+for)?\s+(.+)$""")

    fun parse(input: String): CommandIntent.SearchInApp? {
        val t = input.trim().trimEnd('.', '!', '?').replace(Regex("""\s+"""), " ")
        val l = t.lowercase()
        if (l.isEmpty()) return null

        openThenSearch.matchEntire(l)?.let { m ->
            return CommandIntent.SearchInApp(clean(m.groupValues[2]), m.groupValues[1].trim(), l)
        }
        searchQueryInApp.matchEntire(l)?.let { m ->
            val q = clean(m.groupValues[1]); val app = m.groupValues[2].trim()
            val raw = l.replace(Regex("""^(?:search|look\s+up|find)(?:\s+for)?\s+"""), "")
            return CommandIntent.SearchInApp(q, app, raw)
        }
        searchAppFor.matchEntire(l)?.let { m ->
            return CommandIntent.SearchInApp(clean(m.groupValues[2]), m.groupValues[1].trim(), l.removePrefix("search "))
        }
        val googleApps = setOf("google chrome", "google maps", "google pay", "google drive", "google photos", "google meet", "google play", "google home", "google keep")
        if (l.startsWith("search ") || (l.startsWith("google ") && l !in googleApps) || l.startsWith("look up ")) {
            plain.matchEntire(l)?.let { m ->
                val q = clean(m.groupValues[1])
                if (q.isNotEmpty()) return CommandIntent.SearchInApp(q, null, q)
            }
        }
        appSearch.matchEntire(l)?.let { m ->
            val first = m.groupValues[1]
            if (first !in setOf("web", "google", "please", "nexa", "riya")) {
                return CommandIntent.SearchInApp(clean(m.groupValues[2]), first.trim(), l)
            }
        }
        return null
    }

    private fun clean(q: String) = q.trim().replace(webTail, "").trim()
}
