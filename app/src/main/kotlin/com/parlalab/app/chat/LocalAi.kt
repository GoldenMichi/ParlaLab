package com.parlalab.app.chat

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.AssetFileDescriptor
import android.content.res.AssetManager
import android.database.sqlite.SQLiteDatabase
import android.os.Process
import com.parlalab.core.chat.ChatModel
import com.parlalab.core.semantic.WordMeanings
import com.parlalab.core.translate.Bilingual
import com.parlalab.core.translate.BilingualEntry
import com.parlalab.core.translate.SentencePiece
import com.parlalab.core.translate.Translator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicInteger

enum class AiStatus { READY, MISSING, UNSUPPORTED }

/** Qué significa un texto seleccionado. [phrase] es la oración donde aparece y [phraseMeaning], su traducción. */
data class TextMeaning(val text: String, val entries: List<BilingualEntry>, val translation: String?, val phrase: String?, val phraseMeaning: String?) {
    /** Significado corto, para la tarjeta de Anki. */
    val summary: String get() = entries.flatMap { it.translations.take(2) }.distinct().take(4).joinToString(", ").ifEmpty { translation.orEmpty() }
}

/**
 * La IA de conversación, el traductor y el diccionario. Vienen en un segundo APK, «ParlaLab IA»,
 * que solo contiene datos: así, actualizar la app no obliga a descargar otra vez más de un giga.
 */
class LocalAi(private val context: Context, private val words: suspend () -> WordMeanings) {
    private val lock = Mutex()
    private val screens = AtomicInteger()
    @Volatile private var opening: NativeChat? = null
    private var chat: NativeChat? = null
    private var translator: Translator? = null
    private var network: OnnxTranslation? = null
    private var dictionary: SQLiteDatabase? = null

    fun status(): AiStatus = when {
        !Process.is64Bit() -> AiStatus.UNSUPPORTED
        assets() == null -> AiStatus.MISSING
        else -> AiStatus.READY
    }

    /** La IA completa necesita teléfonos con 6 GB de memoria o más (Android informa algo menos). */
    val suggestsFull: Boolean
        get() {
            val memory = ActivityManager.MemoryInfo()
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(memory)
            return memory.totalMem > 5_200_000_000L
        }

    /** De 0 a 1 mientras se abre el modelo; null si ya está listo. */
    val loading: Float? get() = opening?.loading

    suspend fun chat(): ChatModel = lock.withLock {
        // Una vez empezado hay que terminar de abrirlo: si no, quedaría en memoria sin dueño.
        chat ?: withContext(NonCancellable + Dispatchers.IO) {
            try {
                val engine = NativeChat()
                opening = engine
                file("chat/model.bin").use { engine.open(it) }
                engine
            } catch (e: LinkageError) {
                throw IllegalStateException("Este teléfono no es compatible con el motor de la IA.", e)
            } finally {
                opening = null
            }
        }.also { chat = it }
    }

    suspend fun meaning(selection: String, sentence: String): TextMeaning {
        val bases = words()
        return withContext(Dispatchers.IO) {
            val text = selection.trim()
            val entries = Bilingual.lookups(text) { bases.bases(it) }.firstNotNullOfOrNull { form -> find(form).ifEmpty { null } }.orEmpty()
            val whole = sentence.trim().takeIf { it.isNotEmpty() && it != text }
            TextMeaning(text, entries, if (entries.isEmpty()) translate(text) else null, whole, whole?.let { translate(it) })
        }
    }

    private fun find(form: String): List<BilingualEntry> {
        val rows = ArrayList<Bilingual.Row>()
        dictionary().rawQuery("SELECT lexentry, sense, trans_list, score FROM translation WHERE written_rep = ?", arrayOf(form)).use { c ->
            while (c.moveToNext()) rows += Bilingual.Row(c.getString(0).orEmpty(), c.getString(1), c.getString(2).orEmpty(), c.getDouble(3))
        }
        return Bilingual.entries(rows)
    }

    private suspend fun translate(text: String): String = lock.withLock {
        val ready = translator ?: run {
            val ids = JSONObject(asset("translator/vocab.json").decodeToString()).let { json -> json.keys().asSequence().associateWith { json.getInt(it) } }
            Translator(SentencePiece(asset("translator/source.spm")), ids, openNetwork().also { network = it })
        }.also { translator = it }
        ready.translate(text)
    }

    private fun openNetwork() = try {
        OnnxTranslation(map("translator/encoder.bin"), map("translator/decoder.bin"))
    } catch (e: LinkageError) {
        throw IllegalStateException("Este teléfono no es compatible con el traductor.", e)
    }

    /** SQLite necesita un archivo suelto: se copia la primera vez y cuando cambia el APK de la IA. */
    @Synchronized private fun dictionary(): SQLiteDatabase = dictionary ?: run {
        val version = context.packageManager.getPackageInfo(PACKAGE, 0).lastUpdateTime
        val file = File(context.filesDir, "dictionary-$version.sqlite3")
        if (!file.exists()) {
            context.filesDir.listFiles { f -> f.name.startsWith("dictionary-") }?.forEach { it.delete() }
            val partial = File(file.path + ".tmp")
            requireAssets().open("dictionary/en-es.sqlite3").use { input -> partial.outputStream().use { input.copyTo(it) } }
            check(partial.renameTo(file)) { "No se pudo copiar el diccionario." }
        }
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).also { dictionary = it }
    }

    /** Una pantalla de conversación empieza a usar la IA. */
    fun enter() { screens.incrementAndGet() }

    /** Al cerrarse la última, se liberan los modelos: ocupan demasiada memoria para dejarlos abiertos. */
    suspend fun leave() {
        screens.decrementAndGet()
        lock.withLock {
            if (screens.get() > 0) return
            chat?.close()
            chat = null
            network?.close()
            network = null
            translator = null
        }
    }

    // ---- Archivos del APK de la IA ----

    private fun assets(): AssetManager? = try {
        // Solo vale un APK firmado con la misma clave que esta app.
        if (context.packageManager.checkSignatures(context.packageName, PACKAGE) != PackageManager.SIGNATURE_MATCH) null
        else context.createPackageContext(PACKAGE, 0).assets
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    private fun requireAssets() = checkNotNull(assets()) { "Falta instalar ParlaLab IA." }
    private fun file(path: String): AssetFileDescriptor = requireAssets().openFd(path)
    private fun asset(path: String): ByteArray = requireAssets().open(path).use { it.readBytes() }
    private fun map(path: String): ByteBuffer = file(path).use { f ->
        FileInputStream(f.fileDescriptor).channel.map(FileChannel.MapMode.READ_ONLY, f.startOffset, f.length)
    }

    companion object {
        const val PACKAGE = "com.parlalab.ia"
        private const val DOWNLOADS = "https://github.com/GoldenMichi/ParlaLab/releases/download/ia"
        const val FULL_URL = "$DOWNLOADS/ParlaLab-IA.apk"
        const val LIGHT_URL = "$DOWNLOADS/ParlaLab-IA-ligera.apk"
    }
}
