package com.parlalab.app.chat

import android.content.Context
import com.parlalab.core.grammar.GrammarChecker
import com.parlalab.core.grammar.GrammarReview
import com.parlalab.core.semantic.WordMeanings
import com.parlalab.core.translate.SentencePiece
import com.parlalab.core.translate.Translator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Corrector gramatical del inglés, incluido en la app: un modelo T5 pequeño entrenado solo para corregir.
 * Acierta más que la IA de conversación, responde en décimas de segundo y es el mismo con las dos.
 */
class LocalGrammar(private val context: Context, words: suspend () -> WordMeanings) {
    private val lock = Mutex()
    private var network: OnnxTranslation? = null
    private var writer: Translator? = null
    private val checker = GrammarChecker(::rewrite, words)

    suspend fun check(text: String): GrammarReview? = withContext(Dispatchers.IO) { checker.check(text) }

    /** Lo abre por adelantado. */
    suspend fun prepare() { withContext(Dispatchers.IO) { lock.withLock { open() } } }

    private suspend fun rewrite(sentence: String): String = lock.withLock { open().translate("gec: $sentence") }

    private fun open(): Translator = writer ?: run {
        val pieces = SentencePiece(context.assets.open("grammar/pieces.spm").use { it.readBytes() })
        val opened = try {
            OnnxTranslation(map("grammar/encoder.bin"), map("grammar/decoder.bin"))
        } catch (e: LinkageError) {
            throw IllegalStateException("Este teléfono no es compatible con el corrector.", e)
        }
        network = opened
        Translator(pieces, pieces.ids, opened).also { writer = it }
    }

    private fun map(path: String): ByteBuffer = context.assets.openFd(path).use { f ->
        FileInputStream(f.fileDescriptor).channel.map(FileChannel.MapMode.READ_ONLY, f.startOffset, f.length)
    }

    suspend fun close() = lock.withLock {
        network?.close()
        network = null
        writer = null
    }
}
