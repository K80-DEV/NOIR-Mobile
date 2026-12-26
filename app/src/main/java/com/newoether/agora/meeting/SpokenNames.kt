package com.newoether.agora.meeting

/** One or two words that start with a capital letter, such as "Dana" or "Dana O'Neil" or "Ana-Maria". */
private const val NAME = "(\\p{Lu}[\\p{L}'\u2019-]{1,24}(?: \\p{Lu}[\\p{L}'\u2019-]{1,24})?)"

/** Phrases that nobody uses for anything but a name. The part in front may be written in any way. */
private val SURE = listOf(
    "my name is", "my name's", "the name is", "the name's", "mein name ist", "ich hei(?:\u00dfe|sse)", "je m['\u2019]appelle", "mon nom est", "je me nomme",
    "me llamo", "mi nombre es", "me chamo", "meu nome \u00e9", "o meu nome \u00e9", "mi chiamo", "il mio nome \u00e8", "\u043c\u0435\u043d\u044f \u0437\u043e\u0432\u0443\u0442", "\u043c\u043e\u0451 \u0438\u043c\u044f", "\u043c\u043e\u0435 \u0438\u043c\u044f",
    "t\u00f4i t\u00ean l\u00e0", "t\u00ean t\u00f4i l\u00e0", "ik heet", "mijn naam is", "nazywam si\u0119", "mam na imi\u0119",
).map { Regex("(?iu:(?<![\\p{L}])$it),? $NAME") }

/** "I'm Dana" could also be "I'm German", so there has to be a greeting before it or something typical after it. */
private const val I_AM = "(?iu:i['\u2019]m|i am|this is|ich bin|hier ist|je suis|c['\u2019]est|soy|sou(?: o| a)?|io sono|ik ben)"
private val LIKELY = listOf(
    Regex("(?iu:(?<![\\p{L}])(?:hi|hello|hey|good morning|good afternoon|good evening|hallo|guten morgen|guten tag|guten abend|bonjour|bonsoir|salut|hola|buenos d\u00edas|buenas tardes|ol\u00e1|oi|bom dia|boa tarde|ciao|buongiorno)(?: (?:everyone|everybody|all|there|guys|team|zusammen|alle|\u00e0 tous|tout le monde|a todos|todos|gente|pessoal|a tutti))?)[,.!]? (?iu:und |and |et |y |e )?$I_AM $NAME"),
    Regex("(?<![\\p{L}])$I_AM $NAME(?=(?:,? (?iu:speaking|here|from|with the|with a|and i|and i['\u2019]m|and i['\u2019]ll|und ich|vom|von der|von|aus dem|et je|y soy|y trabajo|e trabalho|e sou)(?![\\p{L}])))"),
    Regex("^$NAME (?iu:here|speaking)(?=[,.!])"),
)

/** Written without spaces, so the name ends where the sentence does or a typical word follows. */
private val ASIAN = listOf(
    Regex("(?:\u6211\u53eb|\u6211\u7684\u540d\u5b57\u662f|\u6211\u7684\u540d\u5b57\u53eb|\u6211\u540d\u53eb)(\\p{script=Han}{2,4})(?=[\uff0c\u3002,.\uff01!\u3001]|$)"),
    Regex("(?:\u79c1\u306e\u540d\u524d\u306f|\u540d\u524d\u306f)([\\p{script=Han}\\p{script=Katakana}\\p{script=Hiragana}\u30fc]{2,8}?)(?:\u3067\u3059|\u3068\u7533\u3057\u307e\u3059|\u3068\u8a00\u3044\u307e\u3059|\u3068\u3044\u3044\u307e\u3059)"),
    Regex("([\\p{script=Han}\\p{script=Katakana}\u30fc]{2,8})\u3068\u7533\u3057\u307e\u3059"),
    Regex("(?:\uc81c \uc774\ub984\uc740|\uc800\ub294) ?([\uac00-\ud7a3]{2,4}?)(?:\uc785\ub2c8\ub2e4|\ub77c\uace0 \ud569\ub2c8\ub2e4|\uc774\ub77c\uace0 \ud569\ub2c8\ub2e4)"),
)

/** Written with a capital letter and still no name. */
private val NO_NAMES = (
    "I Not The A An So Just Sorry Sure Here There Your Our My His Her Their Yes No Ok Okay God Mr Mrs Ms Dr Doctor Professor American British English German French Spanish " +
        "Italian Russian Chinese Japanese Korean Vietnamese Arabic Dutch Polish Portuguese Brazilian Canadian Australian Indian Irish Scottish European African Asian Christian Catholic Muslim " +
        "Jewish Monday Tuesday Wednesday Thursday Friday Saturday Sunday Deutscher Deutsche Arzt \u00c4rztin Lehrer Lehrerin Chef Chefin Student Studentin Leiter Leiterin Entwickler Entwicklerin " +
        "Mutter Vater Teil Fan Mitglied Der Die Das Ein Eine Le La Les Un Une El Los"
    ).split(' ').map { it.lowercase() }.toSet()

/** The name that someone gives as their own in [text], or null. Only looks for what people say about themselves. */
internal fun spokenName(text: String): String? {
    val clean = text.replace(Regex("\\s+"), " ")
    for (pattern in SURE + LIKELY) for (match in pattern.findAll(clean)) {
        val words = match.groupValues[1].split(' ')
        if (words.first().lowercase() in NO_NAMES) continue
        // "I'm Dana Monday morning"
        val name = if (words.size > 1 && words[1].lowercase() in NO_NAMES) words.first() else words.joinToString(" ")
        return name.trimEnd('\'', '\u2019', '-')
    }
    return ASIAN.firstNotNullOfOrNull { it.find(clean)?.groupValues?.get(1) }
}

/** Names the people who said who they are. A name from the user or from a known voice always stays. */
internal fun Meeting.withSpokenNames(): Meeting {
    val names = turns.filter { it.person != null && it.text != null }.groupBy { it.person }
        // A name given late is more often somebody else's, in a story or a quote.
        .mapValues { (_, said) -> said.sortedBy { it.start }.take(12).firstNotNullOfOrNull { spokenName(it.text!!) } }
    return copy(people = people.map { person -> names[person.id]?.takeIf { person.name.isEmpty() }?.let { person.copy(name = it, heard = true) } ?: person })
}
