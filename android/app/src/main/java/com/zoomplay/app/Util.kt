package com.zoomplay.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

/** Couleur du thème courant (attribut zBg, zText, zAccent…). */
fun Context.tc(attr: Int): Int {
    val tv = android.util.TypedValue()
    theme.resolveAttribute(attr, tv, true)
    return tv.data
}

fun Context.dp(v: Float): Float = v * resources.displayMetrics.density

/** Ne réécrit le texte que s'il change (sinon l'écran n'est jamais au repos pour les lecteurs d'écran). */
fun TextView.setIfChanged(s: String) { if (text.toString() != s) text = s }

fun fmtTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

fun roundCorners(v: View, radiusPx: Float) {
    v.outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
        }
    }
    v.clipToOutline = true
}

/** Une seule image (logo Zoomplay) pour tous les titres. */
object ArtLoader {
    private val cache = LruCache<String, Bitmap>(48)

    fun load(ctx: Context, t: Track, iv: ImageView, sizePx: Int) {
        iv.tag = t.id
        if (t.cover.isNotEmpty()) {
            val key = t.cover + "@" + sizePx
            var b = cache.get(key)
            if (b == null) {
                try {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(t.cover, o)
                    var s = 1
                    while (o.outWidth / (s * 2) >= sizePx) s *= 2
                    val o2 = BitmapFactory.Options().apply { inSampleSize = s }
                    b = BitmapFactory.decodeFile(t.cover, o2)
                    if (b != null) cache.put(key, b)
                } catch (e: Exception) {
                    b = null
                }
            }
            if (b != null) { iv.setImageBitmap(b); return }
        }
        iv.setImageResource(R.drawable.logo)
    }
}

/** Onglet texte avec un trait sous l'onglet choisi. */
fun tabView(ctx: Context, label: String): TextView {
    val tv = TextView(ctx)
    tv.text = label
    tv.textSize = 13.5f
    tv.maxLines = 1
    tv.gravity = android.view.Gravity.CENTER
    tv.isClickable = true
    tv.isFocusable = true
    tv.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
    return tv
}

fun styleTab(ctx: Context, tv: TextView, on: Boolean) {
    tv.setTextColor(ctx.tc(if (on) R.attr.zText else R.attr.zMuted))
    tv.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
    tv.background = if (on) android.graphics.drawable.LayerDrawable(
        arrayOf(android.graphics.drawable.ColorDrawable(ctx.tc(R.attr.zAccent)))
    ).apply {
        setLayerGravity(0, android.view.Gravity.BOTTOM or android.view.Gravity.FILL_HORIZONTAL)
        setLayerHeight(0, ctx.dp(3f).toInt())
    } else null
}

/** Lit un petit fichier texte choisi par l'utilisateur : UTF-8, UTF-16 ou, à défaut, Windows-1252. */
fun readText(ctx: Context, uri: android.net.Uri, max: Int): String? = try {
    val out = java.io.ByteArrayOutputStream()
    ctx.contentResolver.openInputStream(uri)?.use { input ->
        val buf = ByteArray(16 * 1024)
        while (out.size() <= max) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
    }
    val b = out.toByteArray()
    when {
        b.isEmpty() || b.size > max -> null
        b.size >= 2 && ((b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) || (b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte())) ->
            String(b, Charsets.UTF_16)
        b.contains(0.toByte()) -> null // pas un fichier texte
        else -> {
            val utf = String(b, Charsets.UTF_8)
            if (utf.contains('\uFFFD')) String(b, charset("windows-1252")) else utf.removePrefix("\uFEFF")
        }
    }
} catch (e: Exception) {
    null
}
