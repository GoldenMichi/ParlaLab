package com.parlalab.app.data

import android.content.Context
import android.content.SharedPreferences
import com.parlalab.app.chat.AiVariant
import com.parlalab.core.chat.Tense
import com.parlalab.core.chat.TenseChoice
import com.parlalab.core.model.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Whisper Small acierta más; Vosk responde antes y gasta menos. */
enum class RecognizerEngine { WHISPER, VOSK }

data class AppSettings(
    val recognizer: RecognizerEngine = RecognizerEngine.WHISPER,
    val accent: Accent = Accent.US,
    val speed: Speed = Speed.NORMAL,
    val thresholds: Thresholds = Thresholds(),
    /** Silencio que da por terminada la intervención. */
    val silenceMs: Int = 1_800,
    val roleplayAid: RoleplayTextAid = RoleplayTextAid.FULL,
    val playReferenceFirst: Boolean = false,
    val showTranscript: Boolean = true,
    val roleplayAutoAdvance: Boolean = true,
    val questionDisplay: QuestionDisplay = QuestionDisplay.FULL_TEXT,
    val answerDisplay: AnswerDisplay = AnswerDisplay.FULL_AFTER,
    val qaAutoAdvance: Boolean = false,
    /** Conversación con IA: el usuario habla; si no, escribe. */
    val chatVoice: Boolean = true,
    /** La IA dialoga por audio; si no, por texto. */
    val chatAiVoice: Boolean = false,
    val chatTense: TenseChoice = TenseChoice(Tense.PRESENT_SIMPLE),
    /** Lo mismo para el diálogo rápido. */
    val quickVoice: Boolean = true,
    val quickAiVoice: Boolean = true,
    val ankiDeck: String? = null,
    /** IA elegida para conversar; null hasta que el usuario elige. */
    val aiVariant: AiVariant? = null
)

class SettingsRepository(context: Context, private val recommended: RecognizerEngine) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun update(change: (AppSettings) -> AppSettings) {
        val s = change(_settings.value)
        _settings.value = s
        prefs.edit()
            .putString("recognizer", s.recognizer.name).putString("accent", s.accent.locale).putString("speed", s.speed.name)
            .putInt("pronunciation", s.thresholds.pronunciation).putInt("textMatch", s.thresholds.textMatch)
            .putInt("semantic", s.thresholds.semantic).putBoolean("qaPronunciation", s.thresholds.pronunciationRequiredInQa)
            .putInt("silenceMs", s.silenceMs)
            .putString("roleplayAid", s.roleplayAid.name).putBoolean("referenceFirst", s.playReferenceFirst)
            .putBoolean("showTranscript", s.showTranscript).putBoolean("roleplayAuto", s.roleplayAutoAdvance)
            .putString("questionDisplay", s.questionDisplay.name).putString("answerDisplay", s.answerDisplay.name)
            .putBoolean("qaAuto", s.qaAutoAdvance).putBoolean("chatVoice", s.chatVoice).putBoolean("chatAiVoice", s.chatAiVoice)
            .putString("chatTense", s.chatTense.id).putBoolean("quickVoice", s.quickVoice).putBoolean("quickAiVoice", s.quickAiVoice)
            .putString("ankiDeck", s.ankiDeck).putString("aiVariant", s.aiVariant?.name)
            .apply()
    }

    private fun load(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            recognizer = enumOr("recognizer", recommended),
            accent = Accent.fromLocale(prefs.getString("accent", null)),
            speed = enumOr("speed", d.speed),
            thresholds = Thresholds(
                prefs.getInt("pronunciation", d.thresholds.pronunciation), prefs.getInt("textMatch", d.thresholds.textMatch),
                prefs.getInt("semantic", d.thresholds.semantic), prefs.getBoolean("qaPronunciation", d.thresholds.pronunciationRequiredInQa)
            ),
            silenceMs = prefs.getInt("silenceMs", d.silenceMs),
            roleplayAid = enumOr("roleplayAid", d.roleplayAid),
            playReferenceFirst = prefs.getBoolean("referenceFirst", d.playReferenceFirst),
            showTranscript = prefs.getBoolean("showTranscript", d.showTranscript),
            roleplayAutoAdvance = prefs.getBoolean("roleplayAuto", d.roleplayAutoAdvance),
            questionDisplay = enumOr("questionDisplay", d.questionDisplay),
            answerDisplay = enumOr("answerDisplay", d.answerDisplay),
            qaAutoAdvance = prefs.getBoolean("qaAuto", d.qaAutoAdvance),
            chatVoice = prefs.getBoolean("chatVoice", d.chatVoice),
            chatAiVoice = prefs.getBoolean("chatAiVoice", d.chatAiVoice),
            chatTense = TenseChoice.of(prefs.getString("chatTense", null)) ?: d.chatTense,
            quickVoice = prefs.getBoolean("quickVoice", d.quickVoice),
            quickAiVoice = prefs.getBoolean("quickAiVoice", d.quickAiVoice),
            ankiDeck = prefs.getString("ankiDeck", null),
            aiVariant = AiVariant.entries.firstOrNull { it.name == prefs.getString("aiVariant", null) }
        )
    }

    private inline fun <reified T : Enum<T>> enumOr(key: String, default: T): T =
        prefs.getString(key, null)?.let { saved -> enumValues<T>().firstOrNull { it.name == saved } } ?: default
}
