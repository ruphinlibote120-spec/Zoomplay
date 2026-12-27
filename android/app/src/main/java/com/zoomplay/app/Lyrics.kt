package com.zoomplay.app

import android.content.Context
import android.net.Uri
import java.io.DataInputStream
import java.io.File

/** Paroles d'un titre : ajoutées par l'utilisateur, sinon celles contenues dans le fichier MP3. */
object Lyrics {
    class Line(val ms: Long, val text: String)

    private fun dir(ctx: Context) = File(ctx.filesDir, "lyrics")
    private fun file(ctx: Context, id: Long) = File(dir(ctx), "$id.txt")

    fun saved(ctx: Context): Map<Long, String> =
        (dir(ctx).listFiles() ?: emptyArray()).mapNotNull { f ->
            f.nameWithoutExtension.toLongOrNull()?.let { it to f.readText() }
        }.toMap()

    fun save(ctx: Context, id: Long, text: String) {
        if (text.isBlank()) { file(ctx, id).delete(); return }
        dir(ctx).mkdirs()
        file(ctx, id).writeText(text)
    }

    fun load(ctx: Context, id: Long, uri: Uri): String {
        val f = file(ctx, id)
        if (f.exists()) return f.readText()
        return try { embedded(ctx, uri) } catch (e: Exception) { "" }
    }

    /** Lignes « [mm:ss.xx] texte » : paroles qui suivent la chanson. Vide si le texte n'est pas minuté. */
    fun timed(text: String): List<Line> {
        val tag = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]")
        val out = ArrayList<Line>()
        for (raw in text.lines()) {
            val tags = tag.findAll(raw).toList()
            if (tags.isEmpty()) continue
            val words = raw.substring(tags.last().range.last + 1).trim()
            for (t in tags) {
                val (m, s, f) = t.destructured
                val frac = if (f.isEmpty()) 0L else f.padEnd(3, '0').toLong()
                out.add(Line(m.toLong() * 60_000 + s.toLong() * 1000 + frac, words))
            }
        }
        return if (out.size < 3) emptyList() else out.sortedBy { it.ms }
    }

    /** Cadre « USLT » de l'en-tête ID3v2 (versions 2.3 et 2.4). */
    private fun embedded(ctx: Context, uri: Uri): String {
        val input = ctx.contentResolver.openInputStream(uri) ?: return ""
        DataInputStream(input.buffered()).use { s ->
            val head = ByteArray(10)
            s.readFully(head)
            if (String(head, 0, 3, Charsets.ISO_8859_1) != "ID3") return ""
            val version = head[3].toInt()
            if (version != 3 && version != 4) return ""
            fun safe(b: ByteArray, at: Int) =
                (b[at].toInt() and 127 shl 21) or (b[at + 1].toInt() and 127 shl 14) or
                    (b[at + 2].toInt() and 127 shl 7) or (b[at + 3].toInt() and 127)
            var left = safe(head, 6)
            if (left <= 0 || left > 16 * 1024 * 1024) return ""
            val body = ByteArray(left)
            s.readFully(body)
            var p = 0
            if (head[5].toInt() and 0x40 != 0 && left >= 4) { // en-tête étendu
                p = if (version == 4) safe(body, 0) else 4 + int32(body, 0)
            }
            left = body.size
            while (p >= 0 && p + 10 <= left) {
                val id = String(body, p, 4, Charsets.ISO_8859_1)
                val size = if (version == 4) safe(body, p + 4) else int32(body, p + 4)
                if (size <= 0 || size > left - p - 10) break
                if (id == "USLT") return uslt(body.copyOfRange(p + 10, p + 10 + size))
                p += 10 + size
            }
        }
        return ""
    }

    private fun int32(b: ByteArray, at: Int) =
        (b[at].toInt() and 255 shl 24) or (b[at + 1].toInt() and 255 shl 16) or
            (b[at + 2].toInt() and 255 shl 8) or (b[at + 3].toInt() and 255)

    private fun uslt(f: ByteArray): String {
        if (f.size < 5) return ""
        val enc = f[0].toInt()
        val wide = enc == 1 || enc == 2
        val charset = when (enc) { 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; 3 -> Charsets.UTF_8; else -> Charsets.ISO_8859_1 }
        // après l'encodage et la langue : une description terminée par zéro, puis les paroles
        var p = 4
        while (p < f.size) {
            if (f[p].toInt() == 0 && (!wide || (p + 1 < f.size && f[p + 1].toInt() == 0))) { p += if (wide) 2 else 1; break }
            p += if (wide) 2 else 1
        }
        if (p >= f.size) return ""
        return String(f, p, f.size - p, charset).trim('\u0000', ' ', '\n', '\r').replace("\r\n", "\n").replace('\r', '\n')
    }
}
