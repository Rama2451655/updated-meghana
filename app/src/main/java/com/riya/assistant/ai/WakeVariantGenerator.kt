package com.riya.assistant.ai

import com.riya.assistant.core.model.RiyaSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object WakeVariantGenerator {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(4000, TimeUnit.MILLISECONDS)
        .build()

    private val nonAlphaRegex = Regex("""[^a-z0-9\s]""")
    private val multiSpaceRegex = Regex("""\s+""")

    fun generateLocalVariants(rawName: String, includeGeminiBoost: Boolean = false): Set<String> {
        val base = rawName.trim().lowercase()
            .replace(nonAlphaRegex, " ")
            .replace(multiSpaceRegex, " ")
            .trim()
        val effectiveBase = if (base.isBlank()) "meghna" else base

        val out = linkedSetOf<String>()
        fun addNameForm(candidate: String) {
            val clean = candidate.trim().lowercase().replace(multiSpaceRegex, " ")
            if (clean.length < 2) return
            out.add(clean)
            out.add("hey $clean")
            out.add("hi $clean")
            out.add("ok $clean")
            out.add("okay $clean")
        }

        // Default Meghna + common misspellings ("Meghana", "Megna", etc.) always included
        listOf(
            "meghna", "meghana", "megna", "meghnaa", "meghaa",
            "mehna", "maighna", "meghnu", "meghu", "meghanaa",
            "nexa", "neksa", "nexsa"
        ).forEach { addNameForm(it) }

        addNameForm(effectiveBase)

        val core = effectiveBase.split(" ").filter { it.isNotBlank() }.lastOrNull().orEmpty()
        if (core.length >= 2) {
            addNameForm(core)
            addNameForm(core.replace("a", "aa"))
            addNameForm(core.replace("e", "ee"))
            addNameForm(core.replace("i", "ee"))
            addNameForm(core.replace("o", "oo"))
            addNameForm(core.replace("u", "oo"))
            if (core.endsWith("a")) addNameForm(core.dropLast(1))
            else addNameForm("${core}a")
            if (core.contains("h")) addNameForm(core.replace("h", ""))
            if (core.contains("gh")) addNameForm(core.replace("gh", "g"))
            if (core.contains("ph")) addNameForm(core.replace("ph", "f"))
            if (core.contains("k")) addNameForm(core.replace("k", "c"))
            if (core.contains("c")) addNameForm(core.replace("c", "k"))
            if (core.contains("v")) addNameForm(core.replace("v", "w"))
            if (core.contains("w")) addNameForm(core.replace("w", "v"))
            if (core.endsWith("i")) addNameForm(core.dropLast(1) + "y")
            if (core.endsWith("y")) addNameForm(core.dropLast(1) + "i")
            if (core.length >= 3) {
                for (idx in core.indices) {
                    val dropped = core.removeRange(idx, idx + 1)
                    if (dropped.length >= 2) addNameForm(dropped)
                }
            }
        }

        if (includeGeminiBoost) {
            addNameForm("${effectiveBase}ji")
            addNameForm("${effectiveBase} garu")
        }

        return out
    }

    suspend fun generateVariantsWithGemini(
        name: String,
        apiKey: String,
        modelName: String
    ): Set<String> = withContext(Dispatchers.IO) {
        val local = generateLocalVariants(name, includeGeminiBoost = true).toMutableSet()
        if (apiKey.isBlank()) return@withContext local

        runCatching {
            val prompt =
                "List up to 18 common misspellings, phonetic spellings, and spoken variations of the name \"$name\" " +
                    "(including with 'hey', 'hi', 'ok'). Return only a comma-separated lowercase list with no extra text."
            val payload = JSONObject().apply {
                put("contents", JSONArray().put(
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                ))
                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.3)
                    put("maxOutputTokens", 120)
                })
            }
            val url = "https://generativelanguage.googleapis.com/v1beta/models/${modelName.ifBlank { "gemini-2.5-flash" }}:generateContent?key=${apiKey.trim()}"
            val req = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use
                val bodyStr = resp.body?.string().orEmpty()
                val json = JSONObject(bodyStr)
                val candidates = json.optJSONArray("candidates") ?: return@use
                val textOut = candidates.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text")
                    .orEmpty()
                textOut.split(",", "\n", ";")
                    .map { it.trim().lowercase().replace(nonAlphaRegex, " ").replace(multiSpaceRegex, " ").trim() }
                    .filter { it.length in 2..32 }
                    .forEach { local.add(it) }
            }
        }
        local
    }

    fun buildDynamicWakeRegex(settings: RiyaSettings): Regex {
        val variants = generateLocalVariants(
            rawName = settings.assistantName.ifBlank { "Meghna" },
            includeGeminiBoost = true
        )
        val sorted = variants.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        return Regex(
            pattern = """^\s*(?:(?:hey|hi|ok|okay)\s+)?(?:$sorted)\b[,.!?:\s-]*(.*)$""",
            options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
    }
}
