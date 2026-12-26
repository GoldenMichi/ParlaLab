package com.parlalab.core.parser

import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/** Extrae texto de los archivos que se importan: texto plano, Markdown y Word (.docx). */
object DocumentText {

    const val MAX_BYTES = 2_000_000

    fun extract(bytes: ByteArray): String {
        val isZip = bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
        if (isZip) return docx(bytes) ?: throw IllegalArgumentException("El archivo no es un documento de Word válido.")
        if (bytes.take(5).toByteArray().decodeToString() == "%PDF-") {
            throw IllegalArgumentException("Los PDF no se pueden importar. Copia el texto y pégalo.")
        }
        val text = when {
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> String(bytes, Charsets.UTF_16LE)
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> String(bytes, Charsets.UTF_16BE)
            else -> bytes.decodeToString().let { if ('\uFFFD' in it) String(bytes, Charsets.ISO_8859_1) else it }
        }
        return text.removePrefix("\uFEFF")
    }

    private fun docx(bytes: ByteArray): String? {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: return null
                if (entry.name != "word/document.xml") continue
                val xml = readLimited(zip)
                return xml.replace(Regex("<w:(?:br|cr)\\b[^>]*/>"), "\n")
                    .replace(Regex("<w:tab\\b[^>]*/>"), " ")
                    .replace("</w:p>", "\n")
                    .replace(Regex("<[^>]+>"), "")
                    .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
                    .trim()
            }
        }
    }

    private fun readLimited(zip: ZipInputStream): String {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = zip.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            require(out.size() <= MAX_BYTES * 5) { "El documento es demasiado grande." }
        }
        return out.toString("UTF-8")
    }
}
