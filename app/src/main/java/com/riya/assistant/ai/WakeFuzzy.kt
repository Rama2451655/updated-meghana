package com.riya.assistant.ai

/**
 * Forgiving wake-name matching for mispronounced / misheard / misspelled names.
 * Speech recognizers return things like "magna", "megna", "meg na", "maghna", "megha".
 * Instead of listing spellings, we compare a consonant "skeleton" of the word, so any
 * vowel change, silent h, k/g/c swap, doubled letter or split into two words still matches.
 */
object WakeFuzzy {

    private val PREFIXES = setOf("hey", "hay", "hi", "he", "ok", "okay", "hello", "a", "o")

    /** Spellings whose skeleton is too short/generic to match safely by skeleton alone. */
    private val EXTRA_MEGHNA = setOf("megha", "mega", "mehna", "mehana", "mekna", "megana", "maghna", "meghnaa")

    fun skeleton(word: String): String {
        var s = word.lowercase().filter { it.isLetter() }
        s = s.replace("gh", "g").replace("kh", "k").replace("ph", "f")
            .replace("ck", "k").replace("q", "k").replace("c", "k").replace("x", "ks")
        s = s.replace("h", "")
        s = s.filter { it !in "aeiouwy" }
        val sb = StringBuilder()
        for (ch in s) {
            val c = if (ch == 'k') 'g' else ch          // k/g are easily swapped
            if (sb.isEmpty() || sb.last() != c) sb.append(c)
        }
        return sb.toString()
    }

    private fun targetSkeletons(assistantName: String): Set<String> {
        val out = linkedSetOf("mgn", "ngn")              // Meghna (and "Neghna"-style mishearing)
        val own = skeleton(assistantName.ifBlank { "meghna" })
        if (own.length >= 3) out.add(own)
        return out
    }

    fun looksLikeName(candidate: String, assistantName: String): Boolean {
        val c = candidate.lowercase().filter { it.isLetter() }
        if (c.length < 4) return false
        if (c in EXTRA_MEGHNA) return true
        if (c.first() !in "mn") return false
        return skeleton(c) in targetSkeletons(assistantName)
    }

    /**
     * Returns the command text after a fuzzy-matched wake name ("" = name only), or null if the
     * utterance doesn't start with something that sounds like the name.
     */
    fun matchLeadingName(cleanedUtterance: String, assistantName: String): String? {
        val words = cleanedUtterance.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return null
        var i = 0
        if (words[0].lowercase().filter { it.isLetter() } in PREFIXES && words.size > 1) i = 1
        // 1 word ("magna") or 2 words ("meg na")
        for (n in 1..2) {
            if (i + n > words.size) break
            val joined = words.subList(i, i + n).joinToString("")
            if (looksLikeName(joined, assistantName)) {
                return words.drop(i + n).joinToString(" ").trim(',', '.', '!', '?', ':', ' ')
            }
        }
        return null
    }
}
