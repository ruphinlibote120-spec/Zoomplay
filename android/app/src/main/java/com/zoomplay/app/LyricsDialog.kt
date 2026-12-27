package com.zoomplay.app

import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.session.MediaController
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Fenêtre des paroles : suit la chanson quand les paroles sont minutées (.lrc). */
class LyricsDialog(
    private val act: AppCompatActivity,
    private val controller: () -> MediaController?,
    private val pickFile: (Long) -> Unit
) {
    private val ui = Handler(Looper.getMainLooper())

    fun show() {
        val item = controller()?.currentMediaItem ?: return
        val id = item.mediaId.toLongOrNull() ?: return
        val uri = android.content.ContentUris.withAppendedId(
            android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
        val text = TextView(act)
        text.textSize = 16f
        text.gravity = Gravity.CENTER_HORIZONTAL
        text.setLineSpacing(0f, 1.25f)
        text.setTextColor(act.tc(R.attr.zText))
        text.setPadding(act.dp(22f).toInt(), act.dp(8f).toInt(), act.dp(22f).toInt(), act.dp(16f).toInt())
        text.text = "…"
        val scroll = ScrollView(act)
        scroll.addView(text)

        var raw = ""
        var lines: List<Lyrics.Line> = emptyList()
        var current = -2
        var open = true

        fun paint(now: Int) {
            val out = SpannableStringBuilder()
            var from = 0
            var to = 0
            lines.forEachIndexed { i, l ->
                if (i == now) from = out.length
                out.append(l.text.ifEmpty { "♪" }).append('\n')
                if (i == now) to = out.length
            }
            if (now >= 0) {
                out.setSpan(ForegroundColorSpan(act.tc(R.attr.zAccent)), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                out.setSpan(StyleSpan(Typeface.BOLD), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            text.text = out
            if (now >= 0) text.post {
                val layout = text.layout ?: return@post
                val y = layout.getLineTop(layout.getLineForOffset(from)) - scroll.height / 3
                scroll.smoothScrollTo(0, y.coerceAtLeast(0))
            }
        }

        val follow = object : Runnable {
            override fun run() {
                val pos = controller()?.currentPosition ?: 0L
                val now = lines.indexOfLast { it.ms <= pos + 200 }
                if (now != current && controller()?.currentMediaItem?.mediaId == item.mediaId) {
                    current = now
                    paint(now)
                }
                ui.postDelayed(this, 400)
            }
        }

        val dialog = MaterialAlertDialogBuilder(act, R.style.ZoomDialog)
            .setTitle(item.mediaMetadata.title ?: "Paroles")
            .setView(scroll)
            .setPositiveButton("Fermer", null)
            .setNeutralButton("Ajouter ou modifier") { _, _ -> edit(id, raw) }
            .show()
        dialog.setOnDismissListener { open = false; ui.removeCallbacksAndMessages(null) }

        Thread {
            val found = Lyrics.load(act.applicationContext, id, uri)
            ui.post {
                if (!open) return@post
                raw = found
                lines = Lyrics.timed(found)
                when {
                    found.isBlank() -> text.text = "Pas de paroles pour ce titre.\n\nAppuyez sur « Ajouter ou modifier » pour choisir un fichier .lrc ou .txt, ou pour les coller."
                    lines.isEmpty() -> text.text = found
                    else -> follow.run()
                }
            }
        }.start()
    }

    private fun edit(id: Long, raw: String) {
        val choices = mutableListOf("Choisir un fichier (.lrc ou .txt)", "Écrire ou coller")
        if (Lyrics.saved(act).containsKey(id)) choices.add("Supprimer les paroles ajoutées")
        MaterialAlertDialogBuilder(act, R.style.ZoomDialog)
            .setTitle("Paroles")
            .setItems(choices.toTypedArray()) { _, i ->
                when (i) {
                    0 -> pickFile(id)
                    1 -> write(id, raw)
                    else -> { Lyrics.save(act, id, ""); show() }
                }
            }
            .show()
    }

    private fun write(id: Long, raw: String) {
        val input = EditText(act)
        input.setText(raw)
        input.minLines = 6
        input.gravity = Gravity.TOP
        input.setTextColor(act.tc(R.attr.zText))
        val box = FrameLayout(act)
        box.setPadding(act.dp(20f).toInt(), act.dp(8f).toInt(), act.dp(20f).toInt(), 0)
        box.addView(input)
        MaterialAlertDialogBuilder(act, R.style.ZoomDialog)
            .setTitle("Paroles")
            .setView(box)
            .setPositiveButton("Enregistrer") { _, _ -> Lyrics.save(act, id, input.text.toString()); show() }
            .setNegativeButton("Annuler", null)
            .show()
    }

    /** Fichier choisi par l'utilisateur. */
    fun imported(id: Long, uri: Uri) {
        val text = readText(act, uri, 512 * 1024)
        if (text.isNullOrBlank()) {
            android.widget.Toast.makeText(act, "Ce fichier ne contient pas de texte lisible", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        Lyrics.save(act, id, text)
        android.widget.Toast.makeText(act, "Paroles ajoutées", android.widget.Toast.LENGTH_SHORT).show()
    }
}
