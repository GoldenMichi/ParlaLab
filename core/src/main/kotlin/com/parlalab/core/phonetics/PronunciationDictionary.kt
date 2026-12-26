package com.parlalab.core.phonetics

/**
 * Diccionario CMU (126 000 palabras). Se guarda como un único bloque ordenado y se
 * busca por mitades, para no ocupar decenas de megas en memoria.
 */
class PronunciationDictionary(private val data: ByteArray) {

    data class Entry(val variants: List<String>, val guessed: Boolean)

    operator fun contains(word: String): Boolean = find(word.lowercase()) != null

    /** Pronunciaciones con marca de acento ("HH AH0 L OW1"). Si la palabra no está, se deduce de su escritura. */
    fun lookup(word: String): Entry {
        val key = word.lowercase().replace('’', '\'')
        val found = find(key) ?: find(key.trim('\'')) ?: possessive(key)
        return if (found != null) Entry(found, false) else Entry(LetterToSound.guess(key), true)
    }

    private fun possessive(word: String): List<String>? {
        if (!word.endsWith("'s") && !word.endsWith("s'")) return null
        val base = find(word.dropLast(2)) ?: return null
        return base.map { pron ->
            val last = pron.substringAfterLast(' ').trimEnd('0', '1', '2')
            pron + when (last) {
                "S", "Z", "SH", "ZH", "CH", "JH" -> " IH0 Z"
                "P", "T", "K", "F", "TH" -> " S"
                else -> " Z"
            }
        }
    }

    private fun find(word: String): List<String>? {
        if (word.isEmpty()) return null
        val key = word.encodeToByteArray()
        var low = 0
        var high = data.size
        while (low < high) {
            var start = (low + high) / 2
            while (start > low && data[start - 1] != NEWLINE) start--
            var end = start
            while (end < data.size && data[end] != NEWLINE) end++
            val order = compare(key, start)
            when {
                order == 0 -> return String(data, start + key.size + 1, end - start - key.size - 1).split('|')
                order < 0 -> high = start
                else -> low = end + 1
            }
        }
        return null
    }

    private fun compare(key: ByteArray, start: Int): Int {
        for (i in key.indices) {
            val b = data[start + i]
            if (b == TAB) return 1
            if (key[i] != b) return (key[i].toInt() and 0xFF) - (b.toInt() and 0xFF)
        }
        return if (data[start + key.size] == TAB) 0 else -1
    }

    private companion object {
        const val NEWLINE = '\n'.code.toByte()
        const val TAB = '\t'.code.toByte()
    }
}

/** Lectura aproximada para nombres que no están en el diccionario: una a la inglesa y otra a la española. */
internal object LetterToSound {
    private fun table(text: String) = text.trim().split(Regex("\\s*;\\s*")).associate { it.substringBefore('=') to it.substringAfter('=').trim() }

    private val english = table(
        "tch=CH;igh=AY1;ch=CH;sh=SH;th=TH;ph=F;ck=K;ng=NG;qu=K W;ee=IY1;ea=IY1;oo=UW1;ou=AW1;ow=OW1;ai=EY1;ay=EY1;ey=IY0;ie=IY1;oa=OW1;wh=W;" +
            "ar=AA1 R;or=AO1 R;er=ER0;ir=ER1;ur=ER1;a=AE1;b=B;c=K;d=D;e=EH1;f=F;g=G;h=HH;i=IH1;j=JH;k=K;l=L;m=M;n=N;o=AA1;p=P;q=K;r=R;s=S;t=T;u=AH1;v=V;w=W;x=K S;y=IY0;z=Z"
    )
    private val spanish = table(
        "aya=AA1 Y AA1;ayo=AA1 Y OW1;ayu=AA1 Y UW1;aye=AA1 Y EH1;hua=W AA1;hue=W EH1;gue=G EH1;gui=G IY1;que=K EH1;qui=K IY1;güe=W EH1;ch=CH;ll=Y;rr=R;ce=S EH1;ci=S IY1;ge=HH EH1;gi=HH IY1;au=AW1;ai=AY1;ay=AY1;ei=EY1;oy=OY1;" +
            "ua=W AA1;ue=W EH1;ia=Y AA1;ie=Y EH1;io=Y OW1;ñ=N Y;a=AA1;b=B;c=K;d=D;e=EH1;f=F;g=G;h=;i=IY1;j=HH;k=K;l=L;m=M;n=N;o=OW1;p=P;q=K;r=R;s=S;t=T;u=UW1;v=B;w=W;x=K S;y=Y;z=S;" +
            "á=AA1;é=EH1;í=IY1;ó=OW1;ú=UW1;ü=W"
    )

    fun guess(word: String): List<String> {
        val plain = word.filter { it.isLetter() }
        val silentE = if (plain.length > 3 && plain.endsWith("e") && plain[plain.length - 2] !in "aeiou") plain.dropLast(1) else plain
        return listOf(apply(silentE, english), apply(plain, spanish)).filter { it.isNotEmpty() }.distinct().ifEmpty { listOf("AH0") }
    }

    private fun apply(word: String, rules: Map<String, String>): String {
        val out = mutableListOf<String>()
        var i = 0
        while (i < word.length) {
            val size = (3 downTo 1).firstOrNull { i + it <= word.length && word.substring(i, i + it) in rules }
            if (size == null) { i++; continue }
            rules.getValue(word.substring(i, i + size)).split(' ').filter { it.isNotEmpty() }.forEach { if (out.lastOrNull() != it || it.last().isDigit()) out += it }
            i += size
        }
        return out.joinToString(" ")
    }
}

/** Variantes británicas añadidas a las del diccionario, que es estadounidense. */
internal object BritishVariants {
    private val bath = setOf("bath", "path", "class", "glass", "grass", "pass", "last", "fast", "past", "ask", "after", "answer", "can't", "half", "laugh", "dance", "chance", "plant", "example", "afternoon", "castle", "master", "rather", "aunt", "banana", "tomato")

    fun of(word: String, variants: List<String>): List<String> = (variants + variants.flatMap { pron ->
        val phones = pron.split(' ')
        val silent = phones.flatMapIndexed { i, p ->
            val beforeVowel = phones.getOrNull(i + 1)?.last()?.isDigit() == true
            when {
                p == "R" && i > 0 && !beforeVowel -> emptyList()
                p.startsWith("ER") && !beforeVowel -> listOf("AH" + p.last())
                else -> listOf(p)
            }
        }
        val round = silent.map { if (it.startsWith("AA")) "AO" + it.last() else it }
        listOf(silent, round, if (word in bath) silent.map { if (it.startsWith("AE")) "AA" + it.last() else it } else silent).map { it.joinToString(" ") }
    }).distinct().take(8)
}
