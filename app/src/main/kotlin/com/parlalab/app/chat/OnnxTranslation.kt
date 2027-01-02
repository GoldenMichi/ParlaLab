package com.parlalab.app.chat

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.parlalab.core.translate.TranslationNetwork
import java.nio.ByteBuffer
import java.nio.LongBuffer

/** El traductor OPUS-MT o el corrector gramatical, con ONNX Runtime. Los modelos se leen directamente del APK. */
class OnnxTranslation(encoder: ByteBuffer, decoder: ByteBuffer) : TranslationNetwork, AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(2)
        // Menos memoria a cambio de algo de velocidad: convive con la IA y con Whisper.
        setMemoryPatternOptimization(false)
        setCPUArenaAllocator(false)
        addConfigEntry("session.disable_prepacking", "1")
    }
    private val encoder = env.createSession(encoder, options)
    private val decoder = env.createSession(decoder, options)

    override fun <T> translate(source: LongArray, block: (TranslationNetwork.Decoding) -> T): T {
        val shape = longArrayOf(1, source.size.toLong())
        tensor(source, shape).use { ids ->
            tensor(LongArray(source.size) { 1 }, shape).use { mask ->
                encoder.run(mapOf("input_ids" to ids, "attention_mask" to mask)).use { encoded ->
                    val meaning = encoded[0] as OnnxTensor
                    return block(TranslationNetwork.Decoding { soFar ->
                        tensor(soFar, longArrayOf(1, soFar.size.toLong())).use { written ->
                            decoder.run(mapOf("input_ids" to written, "encoder_attention_mask" to mask, "encoder_hidden_states" to meaning), setOf("logits")).use { out ->
                                val scores = (out[0] as OnnxTensor).floatBuffer
                                val words = scores.remaining() / soFar.size
                                FloatArray(words).also { scores.position(words * (soFar.size - 1)); scores.get(it) }
                            }
                        }
                    })
                }
            }
        }
    }

    private fun tensor(values: LongArray, shape: LongArray) = OnnxTensor.createTensor(env, LongBuffer.wrap(values), shape)

    override fun close() { encoder.close(); decoder.close(); options.close() }
}
