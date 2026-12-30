package com.parlalab.core.practice

import com.parlalab.core.evaluation.AcceptancePolicy
import com.parlalab.core.model.*
import com.parlalab.core.parser.DialogueParser
import com.parlalab.core.progress.ProgressManager
import com.parlalab.core.speech.*
import com.parlalab.core.text.WordAligner
import kotlinx.coroutines.CoroutineScope

data class RoleplayConfig(
    val dialogue: Dialogue,
    val character: String,
    val voices: Map<String, Voice>,
    val textAid: RoleplayTextAid = RoleplayTextAid.FULL,
    /** Oír la frase modelo antes de grabar. */
    val playReferenceFirst: Boolean = false,
    val showTranscript: Boolean = true
)

class RoleplayController(
    val config: RoleplayConfig,
    scope: CoroutineScope,
    kit: SpeechKit,
    progress: ProgressManager,
    settings: PracticeSettings,
    clock: () -> Long = System::currentTimeMillis
) : PracticeController<RoleplayState>(scope, kit, progress, settings, clock) {

    override val machine = StateMachine(RoleplayState.LOAD_DIALOGUE, roleplayEdges) { from, to ->
        !(from == RoleplayState.ACCEPT_OR_RETRY && to == RoleplayState.NEXT_LINE) || accepted
    }
    val history: List<RoleplayState> get() = machine.history

    override val mode = PracticeMode.ROLEPLAY
    override val keepsFeedback get() = true
    override val title = config.dialogue.title
    override val total = config.dialogue.lines.size

    private val line: DialogueLine get() = config.dialogue.lines[index]

    override fun prepare() {
        require(DialogueParser.validate(config.dialogue).none { it.blocking }) { "El diálogo no es válido." }
        machine.go(RoleplayState.IDENTIFY_CHARACTERS)
        require(config.character in config.dialogue.characters) { "El personaje no está en el diálogo." }
        machine.go(RoleplayState.SELECT_CHARACTER)
    }

    override suspend fun loop() {
        while (true) {
            if (line.character == config.character) {
                if (!userTurn(replayPrompt = false)) return
            } else {
                enter(RoleplayState.PLAY_OTHER_CHARACTER, Phase.PLAYING)
                speak(line.text, voiceOf(line.character), SpokenPart.PROMPT)
                if (!advance()) return
            }
        }
    }

    override suspend fun userTurn(replayPrompt: Boolean): Boolean {
        enter(RoleplayState.WAIT_FOR_USER, Phase.WAITING)
        if (config.playReferenceFirst) speak(line.text, voiceOf(line.character), SpokenPart.ANSWER)
        enter(RoleplayState.RECORD_AUDIO, Phase.RECORDING)
        return finishTurn(record())
    }

    override suspend fun evaluate(recording: Recording): Feedback {
        enter(RoleplayState.TRANSCRIBE, Phase.PROCESSING)
        val transcript = transcribe(recording)
        enter(RoleplayState.EVALUATE_PRONUNCIATION, Phase.PROCESSING)
        val pronunciation = kit.pronunciation.evaluate(recording, line.text, settings.accent)
        enter(RoleplayState.VALIDATE_TEXT, Phase.PROCESSING)
        val (text, recognized) = WordAligner.compare(line.text, transcript, pronunciation)
        enter(RoleplayState.ACCEPT_OR_RETRY, Phase.PROCESSING)
        return Feedback(
            attempt = nextAttempt, reference = line.text, recognized = recognized,
            decision = AcceptancePolicy.roleplay(text, pronunciation, settings.thresholds),
            pronunciation = pronunciation, text = text, audioPath = recording.path
        )
    }

    /** Repite la intervención anterior del otro personaje sin mover el turno. */
    override suspend fun replayPrompt() {
        val previous = config.dialogue.lines.getOrNull(index - 1) ?: return
        kit.tts.speak(previous.text, voiceOf(previous.character), settings.speed)
    }

    override fun enterNext() = machine.go(RoleplayState.NEXT_LINE)
    override fun enterFinish() = enter(RoleplayState.FINISH, Phase.FINISHED)
    override fun prompt(index: Int) = config.dialogue.lines[index].text
    override fun reference(index: Int) = config.dialogue.lines[index].text
    override fun referenceVoice(index: Int) = voiceOf(config.dialogue.lines[index].character)

    private fun voiceOf(character: String) = config.voices[character] ?: config.voices.values.first()
}
