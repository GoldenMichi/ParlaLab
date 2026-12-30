package com.parlalab.app.chat

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class AnkiDeck(val id: Long, val name: String)

/** Agrega tarjetas a AnkiDroid mediante su interfaz pública (FlashCardsContract). */
class AnkiDroid(private val context: Context) {
    private val resolver get() = context.contentResolver

    fun isInstalled(): Boolean = context.packageManager.resolveContentProvider(AUTHORITY, 0) != null
    fun hasPermission(): Boolean = ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** Mazos existentes. Falla si AnkiDroid aún no se ha abierto nunca. */
    suspend fun decks(): List<AnkiDeck> = withContext(Dispatchers.IO) {
        val found = ArrayList<AnkiDeck>()
        query("decks").use { c ->
            val id = c.getColumnIndexOrThrow("deck_id")
            val name = c.getColumnIndexOrThrow("deck_name")
            while (c.moveToNext()) found += AnkiDeck(c.getLong(id), c.getString(name))
        }
        found.sortedBy { it.name.lowercase() }
    }

    suspend fun createDeck(name: String): AnkiDeck = withContext(Dispatchers.IO) {
        AnkiDeck(insert("decks", ContentValues().apply { put("deck_name", name) }), name)
    }

    suspend fun add(deck: AnkiDeck, front: String, back: String) = withContext(Dispatchers.IO) {
        val note = insert("notes", ContentValues().apply {
            put("mid", noteType())
            put("flds", html(front) + SEPARATOR + html(back))
            put("tags", "ParlaLab")
        })
        // La nota nace en el mazo predeterminado: hay que mover su tarjeta.
        val moved = resolver.update(uri("notes/$note/cards/0"), ContentValues().apply { put("deck_id", deck.id) }, null, null)
        check(moved > 0) { "AnkiDroid no pudo mover la tarjeta al mazo." }
    }

    /** Tipo de nota propio: los nombres de los que trae Anki cambian con el idioma. */
    private fun noteType(): Long {
        query("models").use { c ->
            val id = c.getColumnIndexOrThrow("_id")
            val name = c.getColumnIndexOrThrow("name")
            val fields = c.getColumnIndexOrThrow("field_names")
            while (c.moveToNext()) if (c.getString(name) == NOTE_TYPE && c.getString(fields).split(SEPARATOR).size == 2) return c.getLong(id)
        }
        val created = insert("models", ContentValues().apply { put("name", NOTE_TYPE); put("field_names", "Front${SEPARATOR}Back"); put("num_cards", 1) })
        resolver.update(uri("models/$created/templates/0"), ContentValues().apply {
            put("card_template_name", "Card 1")
            put("question_format", "{{Front}}")
            put("answer_format", "{{FrontSide}}\n\n<hr id=\"answer\">\n\n{{Back}}")
        }, null, null)
        return created
    }

    /** Sin permiso, se abre el editor de AnkiDroid con la tarjeta ya escrita. */
    fun openEditor(front: String, back: String): Boolean = open(
        Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(PACKAGE).putExtra(Intent.EXTRA_SUBJECT, front).putExtra(Intent.EXTRA_TEXT, back)
    )

    fun openStore(): Boolean = open(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$PACKAGE"))) ||
        open(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$PACKAGE")))

    private fun open(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: ActivityNotFoundException) { false }

    private fun uri(path: String) = Uri.parse("content://$AUTHORITY/$path")
    private fun query(path: String) = checkNotNull(resolver.query(uri(path), null, null, null, null)) { "AnkiDroid no respondió." }
    private fun insert(path: String, values: ContentValues): Long =
        checkNotNull(resolver.insert(uri(path), values)?.lastPathSegment?.toLongOrNull()) { "AnkiDroid no guardó los datos." }

    private fun html(text: String) = text.trim().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br>")

    companion object {
        const val PACKAGE = "com.ichi2.anki"
        const val PERMISSION = "com.ichi2.anki.permission.READ_WRITE_DATABASE"
        const val DEFAULT_DECK = "ParlaLab"
        private const val AUTHORITY = "com.ichi2.anki.flashcards"
        private const val NOTE_TYPE = "ParlaLab"
        private const val SEPARATOR = "\u001f"
    }
}
