package com.newoether.agora.ears

import java.util.Locale

/** What NOIR does itself after the name, at once and without a model. Other ways to say it and other languages go through the AI's tools. */
internal enum class Order {
    /** Save a recording, end everything. */
    LOCK,

    /** Waits for the name and nothing else. */
    STANDBY,

    /** Also writes down everything that is said. */
    EARS, BOTH,

    EYES, RECORD,

    /** Only while something is recorded: these words can mean anything otherwise. */
    SAVE, DELETE,

    /** The recording that was deleted last. */
    BACK;

    companion object {
        private val WORD = Regex("[\\p{L}\\p{N}]+")
        private val AROUND = setOf(
            "please", "now", "thanks", "thank", "bitte", "jetzt", "i", "we", "you", "can", "could", "would", "just", "only", "mode", "on", "for", "me", "a", "bit", "to", "be", "go",
        )
        private val SAID = listOf(
            LOCK to listOf("lock it up", "lock up", "lock it all up", "lock everything up"),
            BOTH to listOf("need your eyes and ears", "need your ears and eyes", "eyes and ears", "ears and eyes"),
            EYES to listOf("need your eyes", "eyes"),
            EARS to listOf("need your ears", "ears"),
            STANDBY to listOf("need standby", "standby", "stand by", "need stand by"),
            RECORD to listOf("record", "record this", "record that", "record it", "start recording", "start to record"),
            SAVE to listOf("save it", "save that", "save this", "save the recording", "stop recording", "stop the recording", "stop and save", "stop and save it"),
            DELETE to listOf("delete it", "delete that", "delete this", "delete the recording", "discard it", "discard the recording", "throw it away"),
            BACK to listOf("bring it back", "bring the recording back", "bring back the recording"),
        ).flatMap { (order, ways) -> ways.map { words(it) to order } }.toMap()

        private fun words(said: String) = WORD.findAll(said.lowercase(Locale.ROOT)).map { it.value }.filter { it !in AROUND }.toList()

        /** Only if nothing else was said: "record the score in my notes" is a wish for the AI. */
        fun of(said: String): Order? = SAID[words(said)]
    }
}
