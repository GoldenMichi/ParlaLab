package com.parlalab.core

import com.parlalab.core.chat.ChatModel
import com.parlalab.core.chat.SentenceWriter
import com.parlalab.core.model.*
import com.parlalab.core.parser.DialogueParser
import com.parlalab.core.parser.QaParser
import com.parlalab.core.practice.*
import com.parlalab.core.progress.ProgressManager
import com.parlalab.core.speech.*
import com.parlalab.core.text.TextNormalizer
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Los servicios se sustituyen por dobles SOLO aquí, para probar el control del flujo. */
class PracticeTest {

    private class World {
        val spoken = mutableListOf<Pair<String, String>>()
        val heard = ArrayDeque<Any>()          // String = lo que dirá el usuario; Problem = fallo al transcribir
        val recordProblems = ArrayDeque<Problem>()
        var pronunciation = 90
        var sounds = emptyList<WordResult>()
        var recordings = 0
        var hang = false
        var evaluateMs = 0L
        val saved = mutableListOf<Feedback>()
        var finished: Boolean? = null
        var closes = 0

        val kit = SpeechKit(
            tts = object : TextToSpeechEngine {
                override suspend fun speak(text: String, voice: Voice, speed: Speed, onWord: (IntRange) -> Unit) {
                    spoken += voice.label to text
                    Regex("\\S+").findAll(text).forEach { onWord(it.range); delay(4) }
                }
            },
            recorder = object : VoiceRecorder {
                override suspend fun record(onLevel: (Float) -> Unit): Recording {
                    recordProblems.removeFirstOrNull()?.let { throw PracticeException(it) }
                    recordings++
                    if (hang) awaitCancellation()
                    onLevel(.5f); yield()
                    return Recording("r$recordings.wav", 1000, false)
                }
                override fun finish() = Unit
            },
            stt = object : SpeechToTextEngine {
                override suspend fun transcribe(recording: Recording): Transcript {
                    yield()
                    return when (val next = heard.removeFirst()) {
                        is Problem -> throw PracticeException(next)
                        is List<*> -> Transcript(next.map { it as String })
                        else -> Transcript(listOf(next as String))
                    }
                }
            },
            pronunciation = object : PronunciationEvaluator {
                override suspend fun evaluate(recording: Recording, referenceText: String, accent: Accent): PronunciationResult {
                    delay(evaluateMs)
                    return PronunciationResult(pronunciation, pronunciation, 80, 100, null, sounds)
                }
            },
            semantic = object : SemanticAnswerEvaluator {
                override suspend fun evaluate(question: String, references: List<String>, answer: String): SemanticResult {
                    val same = references.any { TextNormalizer.normalize(it) == TextNormalizer.normalize(answer) }
                    return SemanticResult(if (same) 100 else 90, SemanticCheck.entries.associateWith { same || it != SemanticCheck.KEY_INFORMATION }, "")
                }
            },
            clips = object : AudioClipPlayer {
                override suspend fun play(path: String, startMs: Long, durationMs: Long?) { spoken += "YO" to path }
            }
        )
        val progress = object : ProgressManager {
            override suspend fun startSession(mode: PracticeMode, title: String, accent: String, totalItems: Int) = 7L
            override suspend fun saveAttempt(sessionId: Long, itemIndex: Int, prompt: String, feedback: Feedback) { saved += feedback }
            override suspend fun finishSession(sessionId: Long, activeMs: Long, completed: Boolean) { yield(); finished = completed; closes++ }
        }
    }

    private val voices = listOf("Jenny", "Guy", "Sonia").map { Voice(it, it, Accent.US) }
    private val dialogue = DialogueParser.parse("Waiter: Good evening!\nCustomer: We have a reservation for two.\nWaiter: Here you are.\nCustomer: Thank you.").dialogue
    private val auto = PracticeSettings(advanceDelayMs = 1)

    private fun CoroutineScope.roleplay(w: World, settings: PracticeSettings = auto, me: String = "Customer") = RoleplayController(
        RoleplayConfig(dialogue, me, VoiceCasting.assign(dialogue.characters, voices)), this, w.kit, w.progress, settings)

    private suspend fun PracticeController<*>.until(what: String = "", test: (PracticeView) -> Boolean): PracticeView = try {
        withTimeout(3000) { while (!test(view.value)) delay(1); view.value }
    } catch (e: TimeoutCancellationException) { throw AssertionError("No llegó a «$what»: ${view.value}") }

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { block(); coroutineContext.cancelChildren() }

    @Test fun `roleplay completo con las voces de cada personaje`() = test {
        val w = World().apply { heard.addAll(listOf("we have a reservation for 2", "thank you")) }
        val c = roleplay(w); c.start()
        val end = c.until("fin") { it.phase == Phase.FINISHED }
        assertEquals(listOf("Jenny" to "Good evening!", "Jenny" to "Here you are."), w.spoken)
        assertEquals(2, end.summary.size); assertEquals(2, w.saved.size)
        c.close(); assertEquals(true, w.finished); assertEquals(1, w.closes)
        assertEquals(listOf(RoleplayState.LOAD_DIALOGUE, RoleplayState.IDENTIFY_CHARACTERS, RoleplayState.SELECT_CHARACTER, RoleplayState.PLAY_OTHER_CHARACTER,
            RoleplayState.NEXT_LINE, RoleplayState.WAIT_FOR_USER, RoleplayState.RECORD_AUDIO, RoleplayState.TRANSCRIBE, RoleplayState.EVALUATE_PRONUNCIATION,
            RoleplayState.VALIDATE_TEXT, RoleplayState.ACCEPT_OR_RETRY, RoleplayState.NEXT_LINE, RoleplayState.PLAY_OTHER_CHARACTER), c.history.take(13))
        assertEquals(RoleplayState.FINISH, c.history.last())
    }

    @Test fun `no avanza hasta que la frase se acepta`() = test {
        val w = World().apply { heard.addAll(listOf("something else entirely", "we have a reservation for two")) }
        val c = roleplay(w); c.start()
        val rejected = c.until("rechazo") { it.phase == Phase.REJECTED }
        assertEquals(1, rejected.index); assertEquals(listOf(RejectReason.TEXT_DIFFERENT), rejected.feedback!!.decision.reasons)
        c.next(); delay(30)
        assertEquals("«siguiente» no salta la validación", 1, c.view.value.index)
        w.hang = false; w.heard += "thank you"
        c.retry()
        val end = c.until("fin") { it.phase == Phase.FINISHED }
        assertEquals(2, end.summary.first().attempts)
    }

    @Test fun `una pronunciacion baja tampoco avanza`() = test {
        val w = World().apply { heard += "we have a reservation for two"; pronunciation = 30 }
        val c = roleplay(w); c.start()
        assertEquals(listOf(RejectReason.PRONUNCIATION_LOW), c.until { it.phase == Phase.REJECTED }.feedback!!.decision.reasons)
    }

    @Test fun `si falla el reconocimiento se reevalua la misma grabacion`() = test {
        val w = World().apply { heard.addAll(listOf(Problem.RECOGNITION_FAILED, "we have a reservation for two", "thank you")) }
        val c = roleplay(w); c.start()
        c.until("problema") { it.problem == Problem.RECOGNITION_FAILED }
        assertEquals(1, w.recordings)
        c.retry(); c.until("fin") { it.phase == Phase.FINISHED }
        assertEquals("no volvió a grabar la primera", 2, w.recordings)
    }

    @Test fun `silencio, permiso y audio ininteligible no cuentan como intento`() = test {
        val w = World().apply { recordProblems += listOf(Problem.MIC_PERMISSION, Problem.NO_SPEECH); heard.addAll(listOf("", "we have a reservation for two", "thank you")) }
        val c = roleplay(w); c.start()
        for (p in listOf(Problem.MIC_PERMISSION, Problem.NO_SPEECH, Problem.NOT_UNDERSTOOD)) { c.until(p.name) { it.problem == p }; assertEquals(0, w.saved.size); c.retry() }
        assertEquals(1, c.until("fin") { it.phase == Phase.FINISHED }.summary.first().attempts)
    }

    @Test fun `pausa durante la grabacion y vuelve al mismo turno`() = test {
        val w = World().apply { hang = true }
        val c = roleplay(w); c.start()
        c.until("graba") { it.phase == Phase.RECORDING && w.recordings == 1 }
        c.pause(); delay(20)
        assertTrue(c.view.value.paused); c.retry(); c.next(); c.repeatPrompt(); delay(20); assertEquals(1, w.recordings)
        w.hang = false; w.heard.addAll(listOf("we have a reservation for two", "thank you"))
        c.resume(); c.until("fin") { it.phase == Phase.FINISHED }
    }

    @Test fun `pausa mientras habla otro personaje y despues de aceptar`() = test {
        val w = World().apply { heard.addAll(listOf("we have a reservation for two", "thank you")) }
        val c = roleplay(w, auto.copy(advanceDelayMs = 60)); c.start()
        c.until("suena") { it.spoken != null }; c.pause(); delay(10); assertEquals(0, c.view.value.index)
        c.resume(); c.until("aceptada") { it.phase == Phase.ACCEPTED }; c.pause(); delay(100)
        assertEquals("en pausa no avanza", 1, c.view.value.index)
        c.resume(); c.until("fin") { it.phase == Phase.FINISHED }
    }

    @Test fun `escuchar el modelo o repetir reinicia el turno sin saltarlo`() = test {
        val w = World().apply { hang = true }
        val c = roleplay(w); c.start()
        c.until { it.phase == Phase.RECORDING && w.recordings == 1 }
        c.listenReference(); c.until { it.phase == Phase.RECORDING && w.recordings == 2 }
        assertEquals("Guy" to "We have a reservation for two.", w.spoken.last())
        c.repeatPrompt(); c.until { it.phase == Phase.RECORDING && w.recordings == 3 }
        assertEquals(1, c.view.value.index)
    }

    @Test fun `comparar mi voz detiene el avance automatico`() = test {
        val w = World().apply { heard.addAll(listOf("we have a reservation for two", "thank you")) }
        val c = roleplay(w, auto.copy(advanceDelayMs = 200)); c.start()
        c.until { it.phase == Phase.ACCEPTED }; c.compare(); delay(500)
        assertEquals(1, c.view.value.index); assertEquals("YO" to "r1.wav", w.spoken.last())
        c.next(); c.until("fin") { it.phase == Phase.FINISHED }
    }

    @Test fun `comparar mientras habla otro personaje usa el modelo de mi frase`() = test {
        val w = World().apply { heard.addAll(listOf("we have a reservation for two", "thank you")) }
        val c = roleplay(w); c.start()
        c.until { it.index == 2 && it.phase == Phase.PLAYING && it.spoken != null }
        c.compare(); c.until("fin") { it.phase == Phase.FINISHED }
        val at = w.spoken.indexOf("YO" to "r1.wav")
        assertEquals("Guy" to "We have a reservation for two.", w.spoken[at - 1])
        assertEquals("el otro personaje repite su frase", "Jenny" to "Here you are.", w.spoken[at + 1])
    }

    @Test fun `salir a la mitad guarda la sesion incompleta`() = test {
        val w = World().apply { hang = true }
        val c = roleplay(w); c.start(); c.until { it.phase == Phase.RECORDING }; c.close()
        assertEquals(false, w.finished)
    }

    private val qa = QaParser.parse("Question 1: How do you go to work?\nAnswer: I go to work by bus.\nQuestion 2: Where?\nAnswer: In Lima.").set
    private fun CoroutineScope.questions(w: World, show: AnswerDisplay = AnswerDisplay.FULL_AFTER, s: PracticeSettings = auto) =
        QaController(QaConfig(qa, voices[0], voices[2], answerDisplay = show), this, w.kit, w.progress, s)

    @Test fun `preguntas - un dato distinto se rechaza y la pregunta se repite`() = test {
        val w = World().apply { heard.addAll(listOf("I go to work by car", "I go to work by bus", "in Lima")) }
        val c = questions(w); c.start()
        val r = c.until { it.phase == Phase.REJECTED }
        assertEquals(listOf(RejectReason.MEANING_DIFFERENT), r.feedback!!.decision.reasons); assertEquals(0, r.index)
        c.retry(); val end = c.until("fin") { it.phase == Phase.FINISHED }
        assertEquals(listOf("How do you go to work?", "How do you go to work?", "Where?"), w.spoken.map { it.second })
        assertEquals(listOf(2, 1), end.summary.map { it.attempts })
        val order = c.history.dropWhile { it != QaState.PLAY_QUESTION }.take(7)
        assertEquals(listOf(QaState.PLAY_QUESTION, QaState.WAIT_FOR_USER, QaState.RECORD_AUDIO, QaState.TRANSCRIBE, QaState.EVALUATE_SEMANTICALLY, QaState.EVALUATE_PRONUNCIATION, QaState.ACCEPT_OR_RETRY), order)
    }

    @Test fun `preguntas - sin avance automatico espera a siguiente`() = test {
        val w = World().apply { heard.addAll(listOf("I go to work by bus", "in Lima")) }
        val c = questions(w, AnswerDisplay.WORD_BY_WORD, auto.copy(autoAdvance = false)); c.start()
        c.until { it.phase == Phase.ACCEPTED && it.answerHeard == "I go to work by bus.".length }; delay(30)
        assertEquals(0, c.view.value.index); assertTrue(w.spoken.contains("Sonia" to "I go to work by bus."))
        c.next(); c.until { it.phase == Phase.ACCEPTED && it.index == 1 }; c.next()
        c.until("fin") { it.phase == Phase.FINISHED }
    }

    @Test fun `otra lectura del mismo audio puede ser la buena`() = test {
        val w = World().apply { heard.addAll(listOf(listOf("I go to work by boss", "I go to work by bus"), "in lima")) }
        val c = questions(w); c.start()
        assertEquals("I go to work by bus", c.until("fin") { it.phase == Phase.FINISHED }.summary.first().recognized)
    }

    @Test fun `agregar mi respuesta como valida exige decirla de nuevo`() = test {
        val w = World().apply { heard.addAll(listOf("I ride the bus", "I ride the bus", "in lima")) }
        val c = questions(w); c.start(); c.until { it.phase == Phase.REJECTED }
        assertEquals("I ride the bus", c.acceptAsAlternative()); delay(20)
        assertEquals("no avanza por sí sola", Phase.REJECTED, c.view.value.phase)
        c.retry(); assertEquals(2, c.until("fin") { it.phase == Phase.FINISHED }.summary.first().attempts)
    }

    @Test fun `los sonidos claros rescatan una palabra mal transcrita, los dudosos no`() = test {
        fun word(text: String, score: Int, approximate: Boolean = false) = WordResult(text, score, WordError.NONE, List(4) { PhonemeResult("x", score) }, approximate = approximate)
        val good = PronunciationResult(90, 90, 90, 100, 90, listOf(word("I", 90), word("live", 90), word("in", 90), word("Huancayo", 60, true)))
        assertEquals(100, com.parlalab.core.text.WordAligner.compare("I live in Huancayo", Transcript(listOf("i live in one cayo")), good).first.words.count { it.kind == DiffKind.MATCH } * 25)
        val bad = good.copy(words = good.words.dropLast(1) + word("Huancayo", 20, true))
        assertTrue(com.parlalab.core.text.WordAligner.compare("I live in Huancayo", Transcript(listOf("i live in one cayo")), bad).first.score < 80)
    }

    @Test fun `una palabra corta mal transcrita entre palabras oidas no bloquea`() {
        val text = "Good evening! We have a reservation for two."
        val sounds = text.split(' ').map { w -> w.trim('!', '.') }.map { WordResult(it, 90, WordError.NONE, List(if (it == "a") 1 else 4) { PhonemeResult("x", 90) }) }
        fun score(said: String) = com.parlalab.core.text.WordAligner.compare(text, Transcript(listOf(said)), PronunciationResult(90, 90, 90, 100, 90, sounds)).first.score
        assertTrue(score("good evening we have the reservation for to you") >= 80)
        val poor = PronunciationResult(20, 20, 90, 100, 90, sounds.map { it.copy(score = 20) })
        assertTrue(com.parlalab.core.text.WordAligner.compare(text, Transcript(listOf("i go to work")), poor).first.score < 30)
    }

    @Test fun `faltan voces instaladas`() {
        val cast = VoiceCasting.assign(listOf("A", "B", "C"), voices.take(1))
        assertEquals(3, cast.values.map { it.pitch }.distinct().size); assertEquals(3, cast.values.map { it.id }.distinct().size)
        assertTrue(VoiceCasting.assign(listOf("A"), emptyList()).isEmpty())
    }

    @Test fun `al pasar de pregunta no queda el resultado anterior`() = test {
        val w = World().apply { heard.addAll(listOf("I go to work by bus", "in Lima")) }
        val c = questions(w, s = auto.copy(autoAdvance = false)); c.start()
        c.until { it.phase == Phase.ACCEPTED }; c.next()
        assertNull("mostraría la respuesta de la pregunta siguiente", c.until { it.index == 1 }.feedback)
    }

    @Test fun `la nota general la marca lo mas flojo`() {
        fun note(content: Int, sound: Int) = Feedback(1, "", "", Decision(true, emptyList()), PronunciationResult(sound, 0, 0, 0, null, emptyList()), text = TextComparison(content, emptyList()), audioPath = "").overall
        assertEquals(100, note(100, 100)); assertEquals(note(90, 60), note(60, 90)); assertEquals(70, note(60, 90)); assertEquals(0, note(0, 0))
    }

    @Test fun `la maquina de estados rechaza saltos`() {
        val m = StateMachine(QaState.RECORD_AUDIO, mapOf(QaState.RECORD_AUDIO to setOf(QaState.TRANSCRIBE), QaState.TRANSCRIBE to setOf(QaState.FINISH))) { _, to -> to != QaState.FINISH }
        assertThrows(IllegalTransition::class.java) { m.go(QaState.NEXT_QUESTION) }
        m.go(QaState.TRANSCRIBE)
        assertThrows(IllegalTransition::class.java) { m.go(QaState.FINISH) }
    }

    // ---- Diálogo rápido ----

    private class Quick(val c: QuickDialogueController, val answers: ArrayDeque<String>, val calls: () -> Int)

    private fun CoroutineScope.quick(w: World, ai: Boolean = true, me: Boolean = true, words: List<String> = listOf("bridge", "pour"), writeMs: Long = 1): Quick {
        val answers = ArrayDeque(listOf("They built a long bridge.", "She pours milk every day."))
        var calls = 0
        val model = object : ChatModel {
            override suspend fun complete(prompt: String, maxTokens: Int, onText: (String) -> Boolean): String { calls++; delay(writeMs); return answers.removeFirstOrNull() ?: "no" }
        }
        val writer = SentenceWriter({ model }) { setOfNotNull(it, if (it == "pours") "pour" else null) }
        return Quick(QuickDialogueController(QuickConfig("Mi lista", words, voices[0], ai, me), writer, this, w.kit, w.progress, auto), answers) { calls }
    }

    @Test fun `dialogo rapido por voz - se envia solo, califica como Roleplay y espera a Siguiente`() = test {
        val w = World().apply { heard.addAll(listOf("they built a long bridge", "they built a long bridge", "she pours milk every day")); pronunciation = 50 }
        val q = quick(w); q.c.start()
        val low = q.c.until("rechazo sin confirmar nada") { it.phase == Phase.REJECTED }
        assertEquals(listOf(RejectReason.PRONUNCIATION_LOW), low.feedback!!.decision.reasons); assertEquals(100, low.feedback!!.contentScore)
        q.c.next(); delay(20); assertEquals("sin la nota mínima no se pasa", 0, q.c.view.value.index)
        w.pronunciation = 90; q.c.retry()
        q.c.until("aceptada") { it.phase == Phase.ACCEPTED }; delay(40)
        assertEquals("no avanza sola", 0, q.c.view.value.index); assertEquals("la siguiente se adelanta", 2, q.c.sentences.value.size)
        q.c.next(); q.c.until("segunda aceptada") { it.index == 1 && it.phase == Phase.ACCEPTED }
        q.c.next(); val end = q.c.until("fin") { it.phase == Phase.FINISHED }
        assertEquals(listOf("bridge", "pour"), end.summary.map { it.prompt }); assertEquals(2, q.calls()); assertEquals(3, w.recordings)
        assertEquals(List(2) { "Jenny" to "They built a long bridge." } + ("Jenny" to "She pours milk every day."), w.spoken)
    }

    @Test fun `dialogo rapido - leer una seleccion no estropea el turno`() = test {
        val w = World(); val q = quick(w, ai = false, me = false); q.c.start()
        q.c.until("escribir") { it.phase == Phase.WRITING }
        q.c.listenText("bridge"); q.c.until("suena") { it.reading }; assertEquals(Phase.WRITING, q.c.view.value.phase)
        q.c.finishWriting("They built a long bridge"); q.c.until("no se pierde lo escrito") { it.phase == Phase.CONFIRMING && !it.reading }
        // En pausa también suena, y sigue en pausa
        q.c.pause(); q.c.listenText("long"); q.c.until("suena") { it.reading }; q.c.until("calla") { !it.reading }; assertTrue(q.c.view.value.paused)
        q.c.repeatPrompt(); q.c.until("suena") { it.reading }; q.c.until("calla") { !it.reading }; assertTrue(q.c.view.value.paused)
        assertEquals(listOf("bridge", "long", "They built a long bridge."), w.spoken.map { it.second })
        q.c.resume(); q.c.until("vuelve a escribir") { it.phase == Phase.WRITING }
    }

    @Test fun `dialogo rapido por texto - sin microfono ni pronunciacion`() = test {
        val w = World(); val q = quick(w, ai = false, me = false); q.c.start()
        q.c.until("escribir") { it.phase == Phase.WRITING }; assertTrue("por texto no suena sola", w.spoken.isEmpty())
        q.c.repeatPrompt(); q.c.until("vuelve a escribir") { it.phase == Phase.WRITING && w.spoken.size == 1 }
        q.c.finishWriting("  "); delay(10); assertEquals(Phase.WRITING, q.c.view.value.phase)
        q.c.finishWriting("They built a bridge"); assertEquals("They built a bridge", q.c.until("confirmar") { it.phase == Phase.CONFIRMING }.heard)
        q.c.correct(); q.c.until("corregir") { it.phase == Phase.WRITING }
        q.c.finishWriting("They broke a wall"); q.c.until("confirmar") { it.phase == Phase.CONFIRMING }; q.c.confirm()
        val bad = q.c.until("rechazo") { it.phase == Phase.REJECTED }.feedback!!
        assertEquals(listOf(RejectReason.TEXT_DIFFERENT), bad.decision.reasons); assertEquals(bad.contentScore, bad.overall); assertNull(bad.pronunciation)
        q.c.retry(); q.c.until("escribir") { it.phase == Phase.WRITING }
        q.c.finishWriting("they built a long bridge"); q.c.until("confirmar") { it.phase == Phase.CONFIRMING }; q.c.confirm()
        assertEquals(100, q.c.until("aceptada") { it.phase == Phase.ACCEPTED }.feedback!!.overall); assertEquals(0, w.recordings)
        q.c.next(); q.c.until("segunda") { it.index == 1 && it.phase == Phase.WRITING }; assertNull(q.c.view.value.feedback)
    }

    @Test fun `dialogo rapido - pausa, retoma y fallos`() = test {
        val w = World().apply { heard.addAll(listOf("they built a long bridge", Problem.NOT_UNDERSTOOD, "they built a long bridge")) }
        val q = quick(w, writeMs = 40); q.c.start()
        q.c.until("escribe la IA") { it.phase == Phase.PREPARING }; q.c.pause(); delay(80)
        assertTrue(w.spoken.isEmpty()); w.pronunciation = 50; q.c.resume(); q.c.until("rechazo") { it.phase == Phase.REJECTED }; assertEquals(1, q.calls())
        q.c.retry(); q.c.until("no se entendió") { it.problem == Problem.NOT_UNDERSTOOD }; w.pronunciation = 90; w.evaluateMs = 60; q.c.retry()
        q.c.until("se evalúa") { it.phase == Phase.PROCESSING && it.state == "EVALUATE" }; q.c.pause(); q.c.resume()
        q.c.until("aceptada") { it.phase == Phase.ACCEPTED }; assertEquals("retoma la grabación que ya existe", 3, w.recordings)
        // La IA no consigue la segunda oración: se avisa y se puede reintentar
        val f = quick(World(), me = false, words = listOf("crane")); f.answers.clear(); f.c.start()
        f.c.until("falla") { it.problem == Problem.AI_FAILED }; f.answers += "The crane lifts a heavy stone."
        f.c.retry(); f.c.until("escribir") { it.phase == Phase.WRITING && it.problem == null }; assertEquals("The crane lifts a heavy stone.", f.c.sentences.value.single())
    }
}
