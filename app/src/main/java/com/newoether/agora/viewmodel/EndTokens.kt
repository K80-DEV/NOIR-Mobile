package com.newoether.agora.viewmodel

/**
 * Models end an answer with a sign that the server which runs them should take away. Some let it through, and then `</s>` is the last
 * thing in the answer. The AI would also see it in its earlier answers and learn to write it.
 */
internal object EndTokens {
    private val tokens = listOf("</s>", "<|im_end|>", "<|endoftext|>", "<|eot_id|>", "<|eom_id|>", "<|end_of_text|>", "<|end|>", "<|return|>",
        "<end_of_turn>", "<eos>", "<\uFF5Cend\u2581of\u2581sentence\uFF5C>")
    private val ended = Regex("(?:\\s*(?:${tokens.joinToString("|", transform = Regex::escape)}))+\\s*$")

    fun strip(text: String): String {
        if (!text.trimEnd().endsWith('>')) return text
        val end = ended.find(text) ?: return text
        val before = text.substring(0, end.range.first)
        return if (closesStrike(before, end.value)) text else before
    }

    /** `<s>old</s>` is a line through a word. */
    private fun closesStrike(before: String, end: String) =
        end.trimStart().startsWith("</s>") && before.split("<s>").size > before.split("</s>").size

    /** For an answer that comes in pieces: holds back what may be the end. */
    class Tail {
        private val held = StringBuilder()
        private val given = StringBuilder()

        fun feed(text: String): String {
            held.append(text)
            val from = held.indices.firstOrNull { held[it] == '<' && mayBeEnd(held.substring(it)) } ?: held.length
            return give(held.substring(0, from)).also { held.delete(0, from) }
        }

        fun finish(): String {
            val rest = held.toString()
            held.clear()
            return give(if (tokens.none(rest::startsWith) || closesStrike(given.toString(), rest)) rest else "")
        }

        fun reset() { held.clear(); given.clear() }

        private fun give(text: String) = text.also(given::append)

        private fun mayBeEnd(text: String): Boolean {
            var rest = text
            while (rest.isNotEmpty()) {
                val token = tokens.firstOrNull(rest::startsWith) ?: return tokens.any { it.startsWith(rest) }
                rest = rest.removePrefix(token).trimStart()
            }
            return true
        }
    }
}
