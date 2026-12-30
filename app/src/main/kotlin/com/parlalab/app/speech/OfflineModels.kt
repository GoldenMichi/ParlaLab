package com.parlalab.app.speech

import android.content.Context
import android.content.res.AssetManager
import com.parlalab.app.data.RecognizerEngine
import com.parlalab.core.phonetics.PhoneticEngine
import com.parlalab.core.phonetics.PronunciationDictionary
import com.parlalab.core.semantic.WordMeanings
import com.parlalab.core.speech.PracticeException
import com.parlalab.core.speech.Problem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.vosk.Model
import java.io.File
import java.io.IOException
import java.util.zip.GZIPInputStream

/**
 * Modelos y diccionarios que vienen dentro del APK. Se cargan la primera vez que
 * hacen falta y se conservan. Los motores nativos leen archivos, así que sus
 * modelos se copian una vez al almacenamiento de la app.
 */
class OfflineModels(private val context: Context) {

    private class Once<T : Any>(private val load: () -> T) {
        private val lock = Mutex()
        @Volatile private var value: T? = null

        suspend fun get(): T = value ?: lock.withLock {
            value ?: withContext(Dispatchers.IO) {
                try {
                    load()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw PracticeException(Problem.RECOGNITION_FAILED, "No se pudieron preparar los motores de voz. ¿Hay espacio libre en el teléfono?", e)
                } catch (e: UnsatisfiedLinkError) {
                    throw PracticeException(Problem.RECOGNITION_FAILED, "Este teléfono no es compatible con el motor de voz.", e)
                }
            }.also { value = it }
        }
    }

    private val recognizerModel = Once { Model(unpack("vosk").path) }
    private val whisperModel = Once { NativeWhisper(context.assets, "whisper/model.bin") }
    private val phoneticEngine = Once<PhoneticEngine> { NativePhonetics(unpack("acoustic").path) }
    private val pronunciations = Once { PronunciationDictionary(language("pronunciation.dat").use { it.readBytes() }) }
    private val wordMeanings = Once { language("meaning.dat").bufferedReader().useLines { WordMeanings(it) } }

    suspend fun recognizer(): Model = recognizerModel.get()
    suspend fun whisper(): NativeWhisper = whisperModel.get()
    suspend fun phonetics(): PhoneticEngine = phoneticEngine.get()
    suspend fun dictionary(): PronunciationDictionary = pronunciations.get()
    suspend fun meanings(): WordMeanings = wordMeanings.get()

    /** Se llama al abrir la app, para que el primer intento no tenga que esperar. */
    suspend fun warmUp(engine: RecognizerEngine) {
        phonetics(); dictionary(); meanings()
        if (engine == RecognizerEngine.WHISPER) whisper() else recognizer()
    }

    private fun language(name: String) = GZIPInputStream(context.assets.open("language/$name"))

    private fun unpack(name: String): File {
        val target = File(context.filesDir, "models/$name-$VERSION")
        val done = File(target, ".done")
        if (done.exists()) return target
        target.deleteRecursively()
        copy(context.assets, name, target)
        if (!done.createNewFile()) throw IOException("No se pudo copiar $name")
        target.parentFile?.listFiles()?.filter { it.name.startsWith("$name-") && it != target }?.forEach { it.deleteRecursively() }
        return target
    }

    private fun copy(assets: AssetManager, path: String, target: File) {
        val children = assets.list(path).orEmpty()
        if (children.isEmpty()) {
            assets.open(path).use { input -> target.outputStream().use { input.copyTo(it) } }
            return
        }
        target.mkdirs()
        children.forEach { copy(assets, "$path/$it", File(target, it)) }
    }

    /** Se aumenta al cambiar los modelos incluidos. */
    private companion object { const val VERSION = 1 }
}
