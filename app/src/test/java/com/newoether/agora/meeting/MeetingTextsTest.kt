package com.newoether.agora.meeting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingTextsTest {
    private fun turn(start: Long, person: Int?, text: String?, end: Long = start + 1_000) = Turn(start, end, person, text)

    @Test fun namesThatPeopleSay() {
        val right = mapOf(
            "Hi everyone, I'm Dana and I run support." to "Dana",
            "my name is Dana O'Neil, nice to meet you" to "Dana O'Neil",
            "Good morning, this is Ana-Maria." to "Ana-Maria",
            "Hello, I am Lee from the office" to "Lee",
            "Yes, I'm Ravi, I work on the app. I'm Ravi with the app team." to "Ravi",
            "Dana here, sorry for being late." to "Dana",
            "Guten Morgen zusammen, ich bin Jürgen." to "Jürgen",
            "Ich heiße Zoë" to "Zoë", "Je m'appelle Élodie" to "Élodie", "Me llamo José" to "José", "Meu nome é João" to "João",
            "Меня зовут Анна" to "Анна", "Tôi tên là Minh" to "Minh", "大家好，我叫王小明，" to "王小明", "私の名前は田中です" to "田中", "저는 김민수입니다" to "김민수",
        )
        for ((said, name) in right) assertEquals(said, name, spokenName(said))
    }

    @Test fun otherThingsPeopleSayAboutThemselvesAreNoNames() {
        for (said in listOf(
            "I'm sorry, I'm late", "Hi, I'm good", "Hello, I'm American", "I'm Dana's boss", "Hey, I'm so tired", "This is Berlin", "This is great", "I'm not Dana", "Hi, this is The Office",
            "Guten Tag, ich bin Arzt", "Ich bin müde", "His name was Dana", "Yes here, please", "Hallo, ich bin Student", "I am Legend is a film", "",
        )) assertNull(said, spokenName(said))
    }

    @Test fun aSpokenNameOnlyFillsAnEmptyPlace() {
        val meeting = Meeting("a", "A", 0, people = listOf(Person(1), Person(2, "Kim"), Person(3)), turns = listOf(turn(0, 1, "Hi, I'm Dana."), turn(1, 2, "Hi, I'm Kimberly."), turn(2, 3, "Fine."), turn(3, 1, "My name is Joe")))
        val named = meeting.withSpokenNames().people
        assertEquals(listOf("Dana", "Kim", ""), named.map { it.name })
        assertEquals(listOf(true, false, false), named.map { it.heard })
        assertFalse(meeting.withSpokenNames().renamed(1, "Danah").people[0].heard)
    }

    @Test fun correctionsBecomeRules() {
        assertEquals(listOf(Fix("cooper netties", "Kubernetes")), fixesIn("We use cooper netties for this.", "We use Kubernetes for this."))
        assertEquals(listOf(Fix("Donna", "Dana"), Fix("Hell", "Hal")), fixesIn("Donna asked Hell about it", "Dana asked Hal about it"))
        assertEquals("a change of mind", emptyList<Fix>(), fixesIn("We meet on Monday", "We meet on Friday evening at Ten"))
        assertEquals("lower case says little", emptyList<Fix>(), fixesIn("there house is big", "their house is big"))
        assertEquals("anew", emptyList<Fix>(), fixesIn("one two three four five six", "Something Else That Was Written By Hand"))
        assertEquals(emptyList<Fix>(), fixesIn("same", "same"))
        assertEquals("only a comma", emptyList<Fix>(), fixesIn("Yes Dana", "Yes, Dana."))
    }

    @Test fun rulesChangeWholeWordsOnly() {
        val fixes = listOf(Fix("cooper netties", "Kubernetes"), Fix("Donna", "Dana"), Fix("here", "Hera"))
        assertEquals("Dana and Madonna: Kubernetes, not Cooper", fixes.applyTo("Donna and Madonna: cooper netties, not Cooper"))
        assertEquals("come here", fixes.applyTo("come here"))
        assertEquals("costs \$1", listOf(Fix("Dollar-One", "\$1")).applyTo("costs Dollar-One"))
    }

    @Test fun theNewestRuleWins() {
        val first = learned(emptyList(), listOf(Fix("Donna", "Dana")))
        assertEquals(listOf(Fix("Donna", "Danah")), learned(first, listOf(Fix("Donna", "Danah"))))
        assertEquals("the other way round", listOf(Fix("Dana", "Donna")), learned(first, listOf(Fix("Dana", "Donna"))))
        assertEquals(200, learned(List(200) { Fix("Word$it", "W$it") }, listOf(Fix("New", "Nu"))).size)
    }

    @Test fun whatIsOverdue() {
        val day = 86_400_000L
        val now = 1000 * day
        fun one(id: String, age: Int, text: String? = "Hi", keep: Boolean = false, state: MeetingState = MeetingState.DONE) = Meeting(id, id, now - age * day - 1, state = state, turns = listOf(turn(0, 1, text)), keep = keep)
        val all = listOf(one("a", 0), one("b", 5), one("c", 10, text = null), one("d", 20, keep = true), one("e", 40), one("f", 50, state = MeetingState.WORKING))
        fun ids(rule: Cleanup, sound: (Meeting) -> Boolean = { true }) = overdue(all, rule, now, sound).map { it.id }
        assertEquals(emptyList<String>(), ids(Cleanup()))
        assertEquals(emptyList<String>(), ids(Cleanup(texts = true)))
        assertEquals("a recording without a text is all there is", listOf("e"), ids(Cleanup(newest = 2)))
        assertEquals(listOf("c", "e"), ids(Cleanup(newest = 2, texts = true)))
        assertEquals(listOf("e"), ids(Cleanup(days = 7)))
        assertEquals(listOf("c", "e"), ids(Cleanup(days = 7, texts = true)))
        assertEquals("already gone", emptyList<String>(), ids(Cleanup(days = 7)) { false })
    }

    @Test fun exports() {
        val meeting = Meeting("a", "Plan *B*\n", 0, 65_000, people = listOf(Person(1, "Da*na"), Person(2)), marks = listOf(900, 70_000), turns = listOf(turn(0, 1, "Hello."), turn(1_000, 2, " Hi. "), turn(2_000, null, ""), turn(61_000, null, "Bye.")))
        val text = MeetingText(meeting) { "Speaker $it" }
        assertEquals("# Plan *B*\n\nToday · 1:05\n\n**Dana [0:00]** Hello.\n\n★ 0:00\n\n**Speaker 2 [0:01]** Hi.\n\n**[1:01]** Bye.\n\n★ 1:10\n", text.markdown("Today"))
        assertEquals("Da*na [0:00]\nHello.\n\nSpeaker 2 [0:01]\nHi.\n\n[1:01]\nBye.\n", text.plain())
        assertTrue(text.subtitles().startsWith("1\n00:00:00,000 --> 00:00:01,000\nDa*na: Hello.\n\n2\n00:00:01,000 --> 00:00:02,000\nSpeaker 2: Hi.\n\n3\n00:01:01,000"))
        val long = MeetingText(meeting.copy(turns = listOf(turn(0, null, "word ".repeat(60).trim(), 60_000)))) { "" }.subtitles().trim().split("\n\n")
        assertTrue(long.all { it.lines()[2].length <= 84 })
        assertTrue(long.last().contains("--> 00:01:00,000"))
        assertEquals(60, long.sumOf { it.lines()[2].split(' ').size })
    }

    @Test fun peopleCanBeCorrected() {
        val meeting = Meeting("a", "A", 0, people = listOf(Person(1), Person(2, "Kim", "v")), turns = listOf(turn(0, 1, "a"), turn(1, 2, "b"), turn(2, 1, "c")))
        val one = meeting.merged(2, 1)
        assertEquals(listOf(Person(1, "Kim", "v")), one.people)
        assertTrue(one.turns.all { it.person == 1 })
        assertEquals(listOf(1, 2, 3), meeting.reassigned(2, null).turns.map { it.person })
        assertEquals("nobody without words", listOf(1), meeting.reassigned(1, 1).people.map { it.id })
        assertEquals("numbers are not used again", 4, meeting.copy(corrections = listOf(Correction(true, 3, 1))).reassigned(0, null).turns[0].person)
        assertEquals("Ann B", meeting.renamed(1, "  Ann\n B ").people[0].name)
    }

    @Test fun newWordsFollowWhatTheUserSaidMeanwhile() {
        val meeting = Meeting("a", "A", 0, people = listOf(Person(1)), corrections = listOf(Correction(true, 3, 2), Correction(true, 2, 1)), turns = listOf(turn(0, 1, "One.")))
        val more = meeting.continued(listOf(turn(1_100, 3, "Two."), turn(5_000, 4, "Three.")))
        assertEquals(listOf(1, 4), more.turns.map { it.person })
        assertEquals("One. Two.", more.turns[0].text)
        assertEquals("the place where the user looks stays", 0L, more.turns[0].start)
        assertEquals(listOf(1, 4), more.people.map { it.id })
    }
}
