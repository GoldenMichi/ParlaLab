package com.parlalab.app.chat

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.database.sqlite.SQLiteDatabase
import android.os.Process
import com.parlalab.core.chat.ChatModel
import com.parlalab.core.chat.ChatPrompt
import com.parlalab.core.chat.sentencesOf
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
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicInteger

enum class AiStatus { READY, MISSING, UNSUPPORTED }

/** La completa conversa mejor; la ligera necesita menos memoria y responde antes. */
enum class AiVariant(file: String) {
    // Nombres distintos de los de antes: un archivo viejo guardado en Descargas podía reemplazar a la otra IA.
    FULL("ParlaLab-IA-completa-v2.apk"), LIGHT("ParlaLab-IA-ligera-v2.apk");

    val url = "https://github.com/GoldenMichi/ParlaLab/releases/download/ia/$file"
}

/** [active] es la que se usa ahora: la elegida si está instalada o, si no, la que haya. */
class AiState(val status: AiStatus, private val packages: Map<AiVariant, String>, val active: AiVariant?, val suggestsFull: Boolean, val speed: AiSpeed?) {
    val installed: Set<AiVariant> get() = packages.keys
}

/** Qué significa un texto seleccionado. [phrase] es la oración donde aparece y [phraseMeaning], su traducción. */
data class TextMeaning(val text: String, val entries: List<BilingualEntry>, val translation: String?, val phrase: String?, val phraseMeaning: String?) {
    /** Significado corto, para la tarjeta de Anki. */
    val summary: String get() = entries.flatMap { it.translations.take(2) }.distinct().take(4).joinToString(", ").ifEmpty { translation.orEmpty() }
}

/**
 * La IA de conversación, el traductor y el diccionario. Vienen en otro APK, «ParlaLab IA» o «ParlaLab IA ligera»,
 * que solo contiene datos: así, actualizar la app no obliga a descargar otra vez más de un giga.
 */
class LocalAi(private val context: Context, private val chosen: () -> AiVariant?, private val words: suspend () -> WordMeanings) {
    private val lock = Mutex()
    private val screens = AtomicInteger()
    @Volatile private var opening: NativeChat? = null
    private var chat: NativeChat? = null
    /** Paquete del que se abrió [chat]. */
    private var chatPackage: String? = null
    private var translator: Translator? = null
    private var network: OnnxTranslation? = null
    private var dictionary: SQLiteDatabase? = null

    fun state(): AiState {
        val packages = if (Process.is64Bit()) installed() else emptyMap()
        val status = if (!Process.is64Bit()) AiStatus.UNSUPPORTED else if (packages.isEmpty()) AiStatus.MISSING else AiStatus.READY
        return AiState(status, packages, activeOf(packages.keys), suggestsFull, chat?.speed ?: speed)
    }

    /** La IA completa necesita teléfonos con 6 GB de memoria o más (Android informa algo menos). */
    private val suggestsFull: Boolean by lazy {
        val memory = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(memory)
        memory.totalMem > 5_200_000_000L
    }

    private var speed: AiSpeed? = null

    /** De 0 a 1 mientras se abre el modelo; null si ya está listo. */
    val loading: Float? get() = opening?.loading

    /** Abre la IA elegida. Si se cambió mientras otra estaba abierta, la reemplaza. */
    suspend fun chat(): ChatModel = lock.withLock {
        val name = withContext(Dispatchers.IO) { active().second }
        if (chatPackage != name) closeChat()
        // Una vez empezado hay que terminar de abrirlo: si no, quedaría en memoria sin dueño.
        chat ?: withContext(NonCancellable + Dispatchers.IO) {
            try {
                val engine = NativeChat()
                opening = engine
                checkNotNull(assets(name)).openFd(MODEL).use { engine.open(it) }
                opening = null
                engine.prepareStart(ChatPrompt.START)
                engine
            } catch (e: LinkageError) {
                throw IllegalStateException("Este teléfono no es compatible con el motor de la IA.", e)
            } finally {
                opening = null
            }
        }.also { chat = it; chatPackage = name }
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

    /** Traduce un mensaje entero, oración por oración: el traductor no está hecho para párrafos. */
    suspend fun translateAll(text: String): String = withContext(Dispatchers.IO) { sentencesOf(text).map { translate(it) }.joinToString(" ") }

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
        val version = context.packageManager.getPackageInfo(active().second, 0).lastUpdateTime
        val file = File(context.filesDir, "dictionary-$version.sqlite3")
        if (!file.exists()) {
            context.filesDir.listFiles { f -> f.name.startsWith("dictionary-") }?.forEach { it.delete() }
            val partial = File(file.path + ".tmp")
            assets().open("dictionary/en-es.sqlite3").use { input -> partial.outputStream().use { input.copyTo(it) } }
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
            closeChat()
            network?.close()
            network = null
            translator = null
        }
    }

    private suspend fun closeChat() {
        speed = chat?.speed ?: speed
        chat?.close()
        chat = null
        chatPackage = null
    }

    // ---- Archivos del APK de la IA ----

    /** Paquete de cada IA instalada. Se distinguen por el tamaño del modelo: en el paquete antiguo puede estar cualquiera de las dos. */
    private fun installed(): Map<AiVariant, String> {
        val found = LinkedHashMap<AiVariant, String>()
        for (name in PACKAGES) try {
            val length = (assets(name) ?: continue).openFd(MODEL).use { it.length }
            found.putIfAbsent(if (length > 900_000_000L) AiVariant.FULL else AiVariant.LIGHT, name)
        } catch (e: IOException) {
            continue // Instalación incompleta
        }
        return found
    }

    private fun activeOf(options: Set<AiVariant>): AiVariant? {
        val wanted = chosen() ?: if (suggestsFull) AiVariant.FULL else AiVariant.LIGHT
        return if (wanted in options) wanted else options.firstOrNull()
    }

    private fun assets(name: String): AssetManager? = try {
        // Solo vale un APK firmado con la misma clave que esta app.
        if (context.packageManager.checkSignatures(context.packageName, name) != PackageManager.SIGNATURE_MATCH) null
        else context.createPackageContext(name, 0).assets
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    private fun active(): Pair<AiVariant, String> {
        val options = installed()
        val variant = checkNotNull(activeOf(options.keys)) { "Falta instalar ParlaLab IA." }
        return variant to options.getValue(variant)
    }

    // El traductor y el diccionario son iguales en las dos: se leen de la que esté en uso.
    private fun assets(): AssetManager = checkNotNull(assets(active().second)) { "Falta instalar ParlaLab IA." }
    private fun asset(path: String): ByteArray = assets().open(path).use { it.readBytes() }
    private fun map(path: String): ByteBuffer = assets().openFd(path).use { f ->
        FileInputStream(f.fileDescriptor).channel.map(FileChannel.MapMode.READ_ONLY, f.startOffset, f.length)
    }

    companion object {
        /** El último es el antiguo, que compartían las dos IA. Se sigue aceptando para no descargar otra vez la que ya está. */
        private val PACKAGES = listOf("com.parlalab.ia.completa", "com.parlalab.ia.ligera", "com.parlalab.ia")
        private const val MODEL = "chat/model.bin"
    }
}
