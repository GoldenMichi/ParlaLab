package com.parlalab.core.phonetics

import com.parlalab.core.model.*
import com.parlalab.core.speech.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt

/** Motor acústico. En Android lo implementa la biblioteca nativa (PocketSphinx). */
interface PhoneticEngine {
    /** Ver el formato en phonetic.c. null si el audio no se puede alinear con la frase. */
    fun assess(pcm: ShortArray, lexicon: String, words: String): String?
}

/**
 * Pronunciation Evaluator sin conexión. Mide, sonido a sonido, cuánto mejor encaja
 * la grabación con el sonido esperado que con cualquier otro del inglés
 * ("goodness of pronunciation"), y añade fluidez, acentuación y entonación.
 */
class PhoneticEvaluator(
    private val engine: suspend () -> PhoneticEngine,
    private val dictionary: suspend () -> PronunciationDictionary,
    private val readPcm: suspend (Recording) -> ShortArray
) : PronunciationEvaluator {

    override suspend fun evaluate(recording: Recording, referenceText: String, accent: Accent): PronunciationResult {
        val pcm = readPcm(recording)
        val words = SpokenForm.of(referenceText)
        if (words.isEmpty() || pcm.size < 3200) throw PracticeException(Problem.NOT_UNDERSTOOD)
        val acoustic = engine()
        val pronunciations = dictionary()
        return withContext(Dispatchers.Default) { assess(acoustic, pronunciations, pcm, words, accent) }
    }

    companion object {
        fun assess(engine: PhoneticEngine, dictionary: PronunciationDictionary, pcm: ShortArray, words: List<SpokenWord>, accent: Accent): PronunciationResult {
            val lexicon = StringBuilder()
            val order = mutableListOf<Unit>()
            words.forEachIndexed { w, word ->
                word.spoken.forEachIndexed { s, text ->
                    val entry = dictionary.lookup(text)
                    val variants = if (accent == Accent.GB) BritishVariants.of(text, entry.variants) else entry.variants
                    val id = "w${w}_$s"
                    order += Unit(id, w, variants, entry.guessed)
                    variants.map { it.replace(Regex("\\d"), "") }.distinct().forEach { lexicon.append(id).append('\t').append(it).append('\n') }
                }
            }
            val output = engine.assess(pcm, lexicon.toString(), order.joinToString(" ") { it.id })
            val track = VoiceTrack(pcm)
            return PhoneticScorer(words, order, output?.let(::parse).orEmpty(), track).score()
        }

        internal fun parse(output: String): List<Segment> {
            val segments = mutableListOf<Segment>()
            for (line in output.lineSequence()) {
                val f = line.split(' ')
                when (f[0]) {
                    "W" -> segments += Segment(f[1].substringBefore('('), f[2].toInt(), f[3].toInt(), mutableListOf())
                    "P" -> segments.last().phones += Phone(f[1], f[2].toInt(), f[3].toInt(), f.drop(4).associate { it.substringBefore('=') to it.substringAfter('=').toDouble() })
                }
            }
            return segments
        }
    }

    internal class Unit(val id: String, val word: Int, val variants: List<String>, val guessed: Boolean)
    internal class Segment(val id: String, val start: Int, val frames: Int, val phones: MutableList<Phone>)
    internal class Phone(val name: String, val start: Int, val frames: Int, val fits: Map<String, Double>)
}

internal class PhoneticScorer(
    private val words: List<SpokenWord>,
    private val order: List<PhoneticEvaluator.Unit>,
    private val segments: List<PhoneticEvaluator.Segment>,
    private val track: VoiceTrack
) {
    private val byId = segments.associateBy { it.id }
    private val spoken = segments.filter { it.id.startsWith("w") }

    fun score(): PronunciationResult {
        val pauses = pausesBefore()
        val results = words.mapIndexed { w, word -> scoreWord(word, order.filter { it.word == w }, pauses[w]) }
        val scored = results.filterIndexed { w, _ -> order.none { it.word == w && it.guessed } }.ifEmpty { results }
        // Las palabras largas pesan más que "a" o "the".
        val accuracy = scored.sumOf { it.score * weight(it) } / scored.sumOf { weight(it) }
        val completeness = 100.0 * results.count { it.error != WordError.OMISSION } / results.size
        val fluency = if (spoken.isEmpty()) 0.0 else fluency(pauses.values.sum())
        val spread = if (spoken.isEmpty()) null else track.pitchSpread(spoken.first().start, spoken.last().run { start + frames })
        val prosody = prosody(results, spread)
        // Mezclar entonación y ritmo no debe tapar sonidos mal dichos: la precisión pesa la mitad.
        val overall = 0.55 * accuracy + 0.15 * fluency + 0.2 * completeness + 0.1 * (prosody ?: accuracy)
        val capped = minOf(overall, accuracy + 5)
        return PronunciationResult(
            overall = capped.roundToInt().coerceIn(0, 100), accuracy = accuracy.roundToInt().coerceIn(0, 100),
            fluency = fluency.roundToInt().coerceIn(0, 100), completeness = completeness.roundToInt(),
            prosody = prosody?.roundToInt()?.coerceIn(0, 100), words = results, monotone = spread != null && spread < MONOTONE
        )
    }

    private fun weight(w: WordResult) = max(1, w.phonemes.size).coerceAtMost(8).toDouble()

    private fun scoreWord(word: SpokenWord, units: List<PhoneticEvaluator.Unit>, pauseFrames: Int?): WordResult {
        val found = units.mapNotNull { byId[it.id] }.filter { it.phones.isNotEmpty() }
        if (found.isEmpty()) return WordResult(word.display, 0, WordError.OMISSION)
        val phones = found.flatMap { segment -> segment.phones.mapIndexed { i, p -> scorePhone(p, i == segment.phones.lastIndex) } }
        val mean = phones.map { it.score }.average()
        val score = (0.6 * mean + 0.4 * phones.minOf { it.score }).roundToInt()
        val pace = found.sumOf { it.frames }.toDouble() / phones.size
        val guessed = units.any { it.guessed }
        val error = when {
            guessed && mean >= 35 -> WordError.NONE
            mean < 22 || (mean < 35 && pace < 5.5) -> WordError.OMISSION
            score < WEAK -> WordError.MISPRONUNCIATION
            else -> WordError.NONE
        }
        val syllables = found.flatMap { segment -> syllables(segment, units.first { it.id == segment.id }.variants) }
        val heard = if (error == WordError.OMISSION || guessed) null else misplacedStress(syllables)
        return WordResult(
            word = word.display, score = if (error == WordError.OMISSION) 0 else score, error = error,
            phonemes = phones, syllables = syllables.map { it.result },
            prosody = buildSet {
                if (pauseFrames != null) add(ProsodyIssue.UNEXPECTED_BREAK)
                if (heard != null) add(ProsodyIssue.WRONG_STRESS)
            },
            heardStress = heard,
            approximate = guessed,
            startMs = found.first().start * 10L, durationMs = found.last().run { start + frames - found.first().start } * 10L
        )
    }

    private fun scorePhone(p: PhoneticEvaluator.Phone, last: Boolean): PhonemeResult {
        val own = p.fits[p.name] ?: return PhonemeResult(Ipa.of(p.name), 100)
        val rival = p.fits.maxBy { it.value }
        var gap = rival.value - own
        // Diferencias normales también entre nativos, sobre todo al final de palabra.
        if (rival.key in tolerated[p.name].orEmpty()) gap *= if (last) 0.35 else 0.7
        val score = (100 * exp(-gap / 42)).roundToInt()
        val problem = when {
            score >= WEAK -> PhonemeProblem.NONE
            p.frames <= 3 && score < 35 -> PhonemeProblem.OMITTED
            rival.key != p.name -> PhonemeProblem.SUBSTITUTED
            else -> PhonemeProblem.WEAK
        }
        return PhonemeResult(Ipa.of(p.name), score, if (problem == PhonemeProblem.SUBSTITUTED) Ipa.of(rival.key) else null, problem)
    }

    // ---- Sílabas y acento ----

    private class Syllable(val result: SyllableResult, val vowel: PhoneticEvaluator.Phone, val primary: Boolean, val prominence: Double)

    private fun syllables(segment: PhoneticEvaluator.Segment, variants: List<String>): List<Syllable> {
        val names = segment.phones.map { it.name }
        val marked = variants.map { it.split(' ') }.firstOrNull { v -> v.map { it.trimEnd('0', '1', '2') } == names } ?: return emptyList()
        val vowels = marked.indices.filter { marked[it].last().isDigit() }
        if (vowels.isEmpty()) return emptyList()
        val starts = vowels.mapIndexed { n, v -> if (n == 0) 0 else onset(names, vowels[n - 1] + 1, v) }
        return vowels.mapIndexed { n, v ->
            val end = starts.getOrNull(n + 1) ?: names.size
            val phones = segment.phones.subList(starts[n], end)
            val vowel = segment.phones[v]
            val primary = marked[v].last() == '1'
            val text = (if (primary && vowels.size > 1) "ˈ" else "") + phones.joinToString("") { Ipa.of(it.name) }
            val score = phones.map { scorePhone(it, false).score }.average().roundToInt()
            Syllable(SyllableResult(text, score, primary), vowel, primary, prominence(vowel))
        }
    }

    private fun onset(names: List<String>, from: Int, vowel: Int): Int {
        val cluster = vowel - from
        if (cluster <= 1) return if (cluster == 1 && names[from] == "NG") vowel else from
        val pair = names[vowel - 2] to names[vowel - 1]
        val legal = pair.second in setOf("R", "L", "W", "Y") && pair.first in setOf("P", "B", "T", "D", "K", "G", "F", "TH", "S", "SH") ||
            pair.first == "S" && pair.second in setOf("T", "P", "K", "M", "N")
        return if (legal) vowel - 2 else vowel - 1
    }

    /** Una sílaba acentuada suena más fuerte, más larga y más aguda. */
    private fun prominence(v: PhoneticEvaluator.Phone): Double {
        val long = if (v.name in setOf("AY", "AW", "OY", "EY", "OW", "IY", "UW", "AA", "AO", "AE", "ER")) 11.0 else 8.0
        val pitch = track.meanPitch(v.start, v.start + v.frames)
        return track.peakDb(v.start, v.start + v.frames) + 6 * ln(v.frames / long) + 0.8 * (pitch ?: 0.0)
    }

    private fun misplacedStress(syllables: List<Syllable>): Int? {
        if (syllables.size < 2) return null
        val expected = syllables.indexOfFirst { it.primary }.takeIf { it >= 0 } ?: return null
        val strongest = syllables.indices.maxBy { syllables[it].prominence }
        return strongest.takeIf { it != expected && syllables[it].prominence - syllables[expected].prominence > STRESS_MARGIN }
    }

    // ---- Fluidez y entonación ----

    /** Silencios de más de 0.4 s dentro de la frase, con la palabra que los sigue. */
    private fun pausesBefore(): Map<Int, Int> {
        val out = mutableMapOf<Int, Int>()
        for (i in 1 until spoken.size) {
            val gap = spoken[i].start - spoken[i - 1].run { start + frames }
            if (gap >= 40) order.firstOrNull { it.id == spoken[i].id }?.let { unit ->
                // Tras un punto o una coma la pausa es natural; solo cuenta si es muy larga.
                out[unit.word] = gap
            }
        }
        return out
    }

    private fun fluency(pausedFrames: Int): Double {
        val seconds = spoken.last().run { start + frames - spoken.first().start } / 100.0
        val vowels = spoken.sumOf { s -> s.phones.count { it.name in Ipa.vowels } }
        val rate = vowels / max(seconds - pausedFrames / 100.0, 0.2)
        val pace = ((rate - 0.8) / 2.0 * 100).coerceIn(0.0, 100.0)
        val silence = pausedFrames / 100.0 / max(seconds, 0.2)
        return pace * (1 - silence.coerceIn(0.0, 0.7))
    }

    private fun prosody(results: List<WordResult>, spread: Double?): Double? {
        val long = results.filter { it.syllables.size > 1 && it.error != WordError.OMISSION }
        if (spread == null && long.isEmpty()) return null
        val melody = spread?.let { ((it - 0.6) / (2.0 - 0.6) * 60 + 40).coerceIn(20.0, 100.0) }
        val stress = if (long.isEmpty()) null else 100.0 * long.count { it.heardStress == null } / long.size
        return listOfNotNull(melody, stress).average()
    }

    private companion object {
        const val WEAK = 60
        const val MONOTONE = 1.1
        const val STRESS_MARGIN = 6.0
        val tolerated = mapOf(
            "T" to setOf("D", "CH", "K"), "D" to setOf("T", "JH", "DH"), "Z" to setOf("S"), "S" to setOf("Z"), "K" to setOf("G", "T", "CH"), "P" to setOf("B", "T"),
            "B" to setOf("P"), "G" to setOf("K"), "V" to setOf("F"), "DH" to setOf("D", "TH"), "AH" to setOf("IH", "EH", "UH", "ER", "AA"), "IH" to setOf("AH", "EH"),
            "ER" to setOf("R", "AH"), "AA" to setOf("AO", "AH"), "AO" to setOf("AA", "OW"), "UH" to setOf("AH", "UW"), "M" to setOf("N"), "N" to setOf("M", "NG"), "L" to setOf("AO", "OW", "W"), "R" to setOf("ER"), "IY" to setOf("EY")
        )
    }
}

/** Alfabeto del motor (ARPAbet) a los símbolos que ve el usuario. */
internal object Ipa {
    private val symbols = mapOf(
        "AA" to "ɑ", "AE" to "æ", "AH" to "ʌ", "AO" to "ɔ", "AW" to "aʊ", "AY" to "aɪ", "B" to "b", "CH" to "tʃ", "D" to "d", "DH" to "ð", "EH" to "ɛ", "ER" to "ɝ", "EY" to "eɪ",
        "F" to "f", "G" to "g", "HH" to "h", "IH" to "ɪ", "IY" to "iː", "JH" to "dʒ", "K" to "k", "L" to "l", "M" to "m", "N" to "n", "NG" to "ŋ", "OW" to "oʊ", "OY" to "ɔɪ", "P" to "p",
        "R" to "r", "S" to "s", "SH" to "ʃ", "T" to "t", "TH" to "θ", "UH" to "ʊ", "UW" to "uː", "V" to "v", "W" to "w", "Y" to "j", "Z" to "z", "ZH" to "ʒ"
    )
    val vowels = setOf("AA", "AE", "AH", "AO", "AW", "AY", "EH", "ER", "EY", "IH", "IY", "OW", "OY", "UH", "UW")
    fun of(name: String): String = symbols[name] ?: name.lowercase()
}
