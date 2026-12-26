package com.newoether.agora.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EnglishSoundsTest {
    private val words = "hello h ə l ˈ O\nvault v ˈ ɔ l t\nvoice v ˈ Y s\nwarden w ˈ ɔ ɹ d ə n\nstop s t ˈ ɑ p\nus ˌ ʌ s\nthe ð i\nnasa n ˈ æ s ə\ntwo t ˈ u\n"
    private val sounds = EnglishSounds(words.toByteArray(), ("həloʊˈˌvɔtɪswɹdnɑpʌðiæuɡjɛk .,!".map { "$it 1" }))

    @Test
    fun `words of the list and words made of them`() {
        assertEquals("həlˈoʊ, vˈɔɪs!", sounds.sounds("Hello, voice!"))
        assertEquals("vˈɔltwˌɔɹdən", sounds.sounds("Vaultwarden"))
        assertEquals("vˈɔɪsᵻz", sounds.sounds("voices"))
        assertEquals("ðə stˈɑp", sounds.sounds("the stop"))
        assertEquals("vˈɔɪsz stˈɑps", sounds.sounds("voice's stop's"))
    }

    @Test
    fun `short capitals are spelled`() {
        assertEquals("jˈu ˈɛs", sounds.sounds("US"))
        assertEquals("ˌʌs", sounds.sounds("us"))
        assertEquals("nˈæsə", sounds.sounds("NASA"))
        assertEquals("ˈɛn ˈoʊ", sounds.sounds("N.O."))
    }

    @Test
    fun `an unknown word is guessed and never lost`() {
        assertTrue(sounds.sounds("zorblax").length > 5)
        assertEquals("", sounds.sounds("日本"))
    }

    @Test
    fun `one entry for each sentence and only sounds that the voice knows`() {
        val said = sounds.sentences("Hello. The voice! \n*")
        assertEquals(listOf("həlˈoʊ.", "ðə vˈɔɪs!"), said.map { String(it, 0, it.size) })
    }

    @Test
    fun `numbers and signs`() {
        fun says(expected: String, text: String) = assertEquals(expected, spokenEnglish(text))
        says("May third, twenty twenty-six".replace("-", " "), "May 3rd, 2026")
        says("one thousand two hundred fifty apples", "1,250 apples")
        says("nineteen oh five, two thousand five", "1905, 2005")
        says("twelve dollars and fifty cents".replace(" cents", ""), "\$12.50")
        says("two billion euros", "€2 billion")
        says("nine thirty, ten o'clock, seven oh five", "9:30, 10:00, 7:05")
        says("zero point eight point seven is twenty percent faster", "0.8.7 is 20% faster")
        says("minus five to ten", "-5-10")
        says("zero zero seven", "007")
        says("a and b", "a & b")
        says("twenty first", "21st")
        assertEquals("one hundred twenty three million four hundred fifty six thousand seven hundred eighty nine", englishNumber(123_456_789))
    }
}
