package com.parlalab.core

import com.parlalab.core.evaluation.*
import com.parlalab.core.model.*
import com.parlalab.core.progress.*
import com.parlalab.core.speech.EndpointDetector
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class EvaluationTest {

    private fun pron(overall: Int) = PronunciationResult(overall, overall, overall, 100, null, emptyList())
    private fun sem(score: Int, vararg failed: SemanticCheck) = SemanticResult(score, SemanticCheck.entries.associateWith { it !in failed }, "")

    @Test fun `aceptacion separa significado y pronunciacion`() {
        val limits = Thresholds()
        assertTrue(AcceptancePolicy.questionAnswer(sem(95), pron(90), limits).accepted)
        assertEquals(listOf(RejectReason.PRONUNCIATION_LOW), AcceptancePolicy.questionAnswer(sem(95), pron(30), limits).reasons)
        assertEquals("similitud alta pero otro dato", listOf(RejectReason.MEANING_DIFFERENT),
            AcceptancePolicy.questionAnswer(sem(95, SemanticCheck.KEY_INFORMATION), pron(90), limits).reasons)
        assertEquals(listOf(RejectReason.MEANING_TOO_FAR), AcceptancePolicy.questionAnswer(sem(50), pron(90), limits).reasons)
        assertTrue(AcceptancePolicy.questionAnswer(sem(95), pron(30), limits.copy(pronunciationRequiredInQa = false)).accepted)
        assertEquals(2, AcceptancePolicy.roleplay(TextComparison(10, emptyList()), pron(10), limits).reasons.size)
    }

    // --- Detección de voz con audio sintético ---
    private fun noise(ms: Int, amp: Int) = ShortArray(16 * ms) { Random(it).nextInt(-amp, amp + 1).toShort() }
    /** Tono modulado a unas 4 sílabas por segundo. */
    private fun voice(ms: Int, amp: Int) = ShortArray(16 * ms) {
        val syllable = sin(PI * 4 * it / 16000).let { s -> s * s }
        (amp * syllable * sin(2 * PI * 180 * it / 16000)).toInt().toShort()
    }
    private fun feed(d: EndpointDetector, vararg parts: ShortArray): EndpointDetector.Status {
        for (p in parts) for (i in p.indices step 320) {
            val chunk = p.copyOfRange(i, minOf(i + 320, p.size))
            val s = d.accept(chunk)
            if (s == EndpointDetector.Status.FINISHED || s == EndpointDetector.Status.NO_SPEECH) return s
        }
        return d.status
    }

    @Test fun `detecta voz, pausas y silencio`() {
        val normal = EndpointDetector()
        assertEquals(EndpointDetector.Status.FINISHED, feed(normal, noise(600, 30), voice(1500, 5000), noise(1000, 30), voice(1000, 5000), noise(2500, 30)))
        assertTrue("una pausa corta no corta la frase: ${normal.elapsedMs}", normal.elapsedMs > 5500)
        assertFalse(normal.noisy)
        val immediate = EndpointDetector()
        assertEquals("habla desde el primer instante", EndpointDetector.Status.FINISHED, feed(immediate, voice(1200, 4000), noise(2500, 30)))
        assertEquals(EndpointDetector.Status.NO_SPEECH, feed(EndpointDetector(), noise(12000, 30)))
        assertEquals("un golpe corto no es voz", EndpointDetector.Status.NO_SPEECH, feed(EndpointDetector(), noise(500, 30), voice(60, 9000), noise(12000, 30)))
        assertEquals("ruido constante no es voz", EndpointDetector.Status.NO_SPEECH, feed(EndpointDetector(), noise(12000, 900)))
    }

    @Test fun `el silencio no se confunde con ruido`() {
        val quiet = EndpointDetector()
        assertEquals(EndpointDetector.Status.NO_SPEECH, feed(quiet, noise(12000, 30)))
        assertFalse(quiet.noisy)
        val zeros = EndpointDetector()
        assertEquals(EndpointDetector.Status.NO_SPEECH, feed(zeros, ShortArray(16 * 12000)))
        assertFalse(zeros.noisy)
    }

    @Test fun `marca el ambiente ruidoso`() {
        val d = EndpointDetector()
        val background = noise(1500, 1500)
        val speech = voice(1500, 6000).mapIndexed { i, v -> (v + background[i]).toShort() }.toShortArray()
        feed(d, noise(3000, 1500), speech, noise(2500, 1500))
        assertEquals(EndpointDetector.Status.FINISHED, d.status)
        assertTrue(d.noisy)
        assertEquals("ruido fuerte y nadie habla", EndpointDetector.Status.NO_SPEECH, feed(EndpointDetector(), noise(12000, 3000)))
    }

    @Test fun `terminar a mano`() {
        val d = EndpointDetector()
        assertEquals(EndpointDetector.Status.NO_SPEECH, d.finish())
        val e = EndpointDetector(); feed(e, noise(300, 30), voice(500, 5000))
        assertEquals(EndpointDetector.Status.FINISHED, e.finish())
    }

    @Test fun estadisticas() {
        val sessions = listOf(
            SessionRecord(1, PracticeMode.ROLEPLAY, "R", 100, 60_000, true, 5),
            SessionRecord(2, PracticeMode.QUESTION_ANSWER, "Q", 200, 30_000, false, 3),
            SessionRecord(3, PracticeMode.ROLEPLAY, "vacía", 300, 1_000, false, 3))
        fun at(s: Long, i: Int, ok: Boolean, p: Int) = AttemptRecord(s, i, "", "", "", ok, 1, 80, p, p, 0)
        val r = StatsCalculator.compute(sessions,
            listOf(at(1, 0, false, 40), at(1, 0, true, 80), at(2, 0, true, 90), at(2, 1, false, 50), at(99, 0, true, 100)),
            listOf(WordRecord(1, "Think", 40, listOf("θ → s")), WordRecord(2, "think", 50, listOf("θ → s")), WordRecord(1, "very", 30, listOf("v"))))
        assertEquals(1, r.conversations); assertEquals(1, r.questionsAnswered); assertEquals(50, r.acceptedPercent)
        assertEquals(65, r.averagePronunciation); assertEquals(1.3, r.averageAttempts, 0.01); assertEquals(91_000, r.totalMs)
        assertEquals(DifficultWord("think", 2, 45), r.difficultWords.first()); assertEquals("θ → s" to 2, r.difficultSounds.first())
        assertEquals(listOf(60, 70), r.evolution.map { it.fluency })
        assertEquals(0, StatsCalculator.compute(emptyList(), emptyList(), emptyList()).acceptedPercent)
    }
}
