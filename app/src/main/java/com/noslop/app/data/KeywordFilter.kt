package com.noslop.app.data

import java.util.concurrent.ConcurrentHashMap

/**
 * NOSLOP_VISIBLE_FILTERS_V1: the negative keywords, ready to be looked for in many texts. A word matches
 * whole words only, in any case. The words of a phrase may be separated by anything that isn't a letter or
 * a digit: "the last battle" also finds "The Last-Battle" and "THE LAST: BATTLE".
 *
 * Plain comparisons instead of a regular expression: the first feed list after a start checks every stored
 * item (20,000 and more on a phone in daily use).
 */
class KeywordFilter(words: List<String>) {
    /** The keywords split into their words, by lower-case first character. */
    private val byFirstChar: Map<Char, List<List<String>>> = words.map { it.trim().lowercase() }
        .filter { it.isNotEmpty() }.distinct()
        .map { word -> word.split(' ', '\t', '\n').filter { it.isNotEmpty() } }
        .groupBy { it.first().first() }

    private val verdicts = ConcurrentHashMap<String, Boolean>()

    fun matches(text: String): Boolean {
        if (byFirstChar.isEmpty()) return false
        for (i in text.indices) {
            // Inside a word nothing can start, except a keyword that begins with a sign ("#ad").
            val c = text[i]
            if (isWordChar(c) && i > 0 && isWordChar(text[i - 1])) continue
            val candidates = byFirstChar[c.lowercaseChar()] ?: continue
            if (candidates.any { startsAt(text, i, it) }) return true
        }
        return false
    }

    /** [matches] for a stored item, worked out once: the feed looks at every stored item for each batch. */
    fun hides(id: String, title: String, excerpt: String?): Boolean {
        if (byFirstChar.isEmpty()) return false
        verdicts[id]?.let { return it }
        return (matches(title) || (excerpt != null && matches(excerpt))).also { verdicts[id] = it }
    }

    private fun startsAt(text: String, start: Int, parts: List<String>): Boolean {
        var at = start
        parts.forEachIndexed { n, part ->
            if (n > 0) {
                val gap = at
                while (at < text.length && !text[at].isLetterOrDigit() && !text.startsWith(part, at, ignoreCase = true)) at++
                if (at == gap) return false
            }
            if (!text.startsWith(part, at, ignoreCase = true)) return false
            at += part.length
        }
        // Korean puts particles straight after a word, so there only its start counts.
        return at >= text.length || !isWordChar(text[at - 1]) || !isWordChar(text[at]) || text[at - 1] in '\uAC00'..'\uD7A3'
    }

    /** Chinese characters and kana count as no word character: those texts have no spaces between words. */
    private fun isWordChar(c: Char) = c == '_' ||
        (c.isLetterOrDigit() && c !in '\u3040'..'\u30FF' && c !in '\u3400'..'\u9FFF' && c !in '\uF900'..'\uFAFF')
}
