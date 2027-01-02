package com.parlalab.app

import android.app.Application
import android.content.Context
import com.parlalab.app.chat.AnkiDroid
import com.parlalab.app.chat.LocalAi
import com.parlalab.app.chat.LocalGrammar
import com.parlalab.app.data.AppDatabase
import com.parlalab.app.data.ChatDao
import com.parlalab.app.data.ProgressRepository
import com.parlalab.app.data.SettingsRepository
import com.parlalab.app.speech.*
import com.parlalab.core.model.QaSet
import com.parlalab.core.phonetics.HearingCheck
import com.parlalab.core.phonetics.PhoneticEvaluator
import com.parlalab.core.practice.PracticeSettings
import com.parlalab.core.practice.QaConfig
import com.parlalab.core.practice.QuickConfig
import com.parlalab.core.practice.RoleplayConfig
import com.parlalab.core.semantic.LocalSemanticEvaluator
import com.parlalab.core.speech.SpeechKit
import com.parlalab.core.speech.VoiceRecorder
import com.parlalab.core.speech.Wav
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class ParlaApp : Application() {
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        // Si falla, el aviso aparece al evaluar el primer intento.
        container.appScope.launch { runCatching { container.models.warmUp(container.settings.settings.value.recognizer) } }
    }
}

/** Dependencias de la aplicación, creadas una sola vez. [recorder] solo se cambia en las pruebas, para leer audio ya grabado. */
class AppContainer(context: Context, recorder: VoiceRecorder? = null) {
    /** Para guardar el cierre de una sesión aunque su pantalla ya no exista. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settings = SettingsRepository(context, SelectableRecognizer.recommended(context))
    private val database = AppDatabase.open(context)
    val progress = ProgressRepository(database.dao())
    val chats: ChatDao = database.chats()
    val models = OfflineModels(context)
    val ai = LocalAi(context, chosen = { settings.settings.value.aiVariant }) { models.meanings() }
    val grammar = LocalGrammar(context) { models.meanings() }
    val anki = AnkiDroid(context)

    private val focus = AudioFocus(context)
    val tts = DeviceTts(context, focus)
    private val phonetics = PhoneticEvaluator({ models.phonetics() }, { models.dictionary() }, { recording ->
        withContext(Dispatchers.Default) { Wav.samples(File(recording.path).readBytes()) }
    })
    val speech = SpeechKit(
        tts = tts,
        recorder = recorder ?: WavRecorder(context, focus) { settings.settings.value.silenceMs },
        stt = SelectableRecognizer(WhisperRecognizer(models), VoskRecognizer(models), models) { settings.settings.value.recognizer },
        pronunciation = phonetics,
        semantic = LocalSemanticEvaluator({ models.meanings() }, { it in models.dictionary() }),
        clips = ClipPlayer(focus),
        hearing = HearingCheck(phonetics) { models.dictionary() }
    )

    /** Práctica preparada en la pantalla de configuración y pendiente de abrir. */
    var roleplayToStart: RoleplayConfig? = null
    var qaToStart: QaConfig? = null
    var quickToStart: QuickConfig? = null

    /** Preguntas en práctica: su id guardado y, si se agregan respuestas válidas, la versión nueva. */
    var qaMaterialId: Long? = null
    val qaEdited = MutableStateFlow<QaSet?>(null)

    fun practiceSettings(autoAdvance: Boolean): PracticeSettings = settings.settings.value.let {
        PracticeSettings(accent = it.accent, speed = it.speed, thresholds = it.thresholds, autoAdvance = autoAdvance)
    }
}
