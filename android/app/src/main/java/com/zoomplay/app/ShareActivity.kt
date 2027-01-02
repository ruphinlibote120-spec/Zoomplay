package com.zoomplay.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.yausername.youtubedl_android.mapper.VideoInfo

/** « Partager → Zoomplay » : montre ce qu'on peut télécharger et avec quelle qualité. */
class ShareActivity : AppCompatActivity() {
    private class Option(val label: String, val sub: String, val kind: Int, val height: Int = 0, val direct: String = "")

    private var url = ""
    private var web: WebMedia? = null
    private var mediaName = "Média"
    private var options: List<Option> = emptyList()

    private val permission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { go() }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(Themes.current(Store(this)).styleRes)
        theme.applyStyle(R.style.ShareOverlay, true)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_share)
        findViewById<View>(R.id.shareRoot).setOnClickListener { finish() }
        findViewById<View>(R.id.sClose).setOnClickListener { finish() }
        findViewById<View>(R.id.sGo).setOnClickListener { askThenGo() }
        start(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        start(intent)
    }

    private fun text(id: Int, value: String) { findViewById<TextView>(id).text = value }

    private fun start(i: Intent) {
        val found = Links.first(i.getStringExtra(Intent.EXTRA_TEXT))
        findViewById<RadioGroup>(R.id.sOptions).removeAllViews()
        findViewById<View>(R.id.sGo).visibility = View.GONE
        findViewById<ImageView>(R.id.sThumb).setImageResource(R.drawable.logo)
        if (found == null) {
            text(R.id.sTitle, "Aucun lien trouvé")
            text(R.id.sSub, "Partagez le lien d'une vidéo ou d'une photo.")
            text(R.id.sStatus, "")
            findViewById<View>(R.id.sWait).visibility = View.GONE
            return
        }
        url = found
        web = WebMedia.pending?.takeIf { it.url == found }
        WebMedia.pending = null
        val m = web
        if (m == null || m.kind == WebMedia.STREAM) analyse(retry = false) else direct(m)
    }

    /** Fichier repéré par le navigateur : rien à analyser. */
    private fun direct(m: WebMedia) {
        mediaName = Engine.fileName(m.title.ifBlank { Uri.parse(m.url).lastPathSegment ?: "Média" })
        text(R.id.sTitle, mediaName)
        text(R.id.sSub, Links.platform(m.referer.ifEmpty { m.url }))
        findViewById<View>(R.id.sWait).visibility = View.GONE
        val ext = WebMedia.extension(m.url, m.kind)?.uppercase() ?: ""
        val file = "Fichier d'origine $ext".trim()
        options = when (m.kind) {
            WebMedia.AUDIO -> listOf(Option("Son", "$file · Ira dans Musique", Job.AUDIO, 0, m.url))
            WebMedia.IMAGE -> listOf(Option("Image", file, Job.PHOTO, 0, m.url))
            else -> listOf(Option("Vidéo", file, Job.VIDEO, 0, m.url), Option("Audio seul", "Ira dans Musique", Job.AUDIO))
        }
        text(R.id.sStatus, "Choisissez")
        show(options)
    }

    private fun analyse(retry: Boolean) {
        val site = Links.platform(url)
        text(R.id.sTitle, "Lien $site")
        text(R.id.sSub, url)
        text(R.id.sStatus, if (retry) "Mise à jour du moteur puis nouvel essai…"
        else "Analyse du lien… La première fois, cela peut prendre une minute.")
        findViewById<View>(R.id.sWait).visibility = View.VISIBLE
        val asked = url
        val m = web
        Thread {
            Engine.update(applicationContext, force = retry)
            var info: VideoInfo? = null
            var error: Throwable? = null
            try {
                info = Engine.info(applicationContext, asked, m?.referer ?: "", m?.ua ?: "")
            } catch (e: Throwable) {
                error = e
                android.util.Log.w("Zoomplay", "analyse $asked", e)
            }
            var list = info?.let { fromInfo(it) } ?: emptyList()
            var name = m?.title?.ifBlank { null } ?: info?.title ?: "Média $site"
            var thumb = info?.thumbnail
            if (list.isEmpty() && m == null) {
                val page = PageMedia.find(asked)
                if (page != null && !(page.video == null && Links.isVideo(asked))) {
                    name = page.title
                    thumb = page.image
                    val l = ArrayList<Option>()
                    page.video?.let { l.add(Option("Vidéo", "Qualité proposée par la page", Job.VIDEO, 0, it)) }
                    page.image?.let { l.add(Option("Photo", if (page.video != null) "Image d'aperçu" else "Image de la page", Job.PHOTO, 0, it)) }
                    list = l
                }
            }
            val picture = thumb?.let { load(it) }
            runOnUiThread {
                if (isDestroyed || asked != url) return@runOnUiThread
                findViewById<View>(R.id.sWait).visibility = View.GONE
                mediaName = name
                text(R.id.sTitle, name)
                text(R.id.sSub, site)
                if (picture != null) findViewById<ImageView>(R.id.sThumb).setImageBitmap(picture)
                options = list
                if (list.isEmpty()) {
                    text(R.id.sStatus, error?.let { Engine.explain(it) + "\n\n" + Engine.detail(it) } ?: "Rien à télécharger sur cette page.")
                    val b = findViewById<TextView>(R.id.sGo)
                    b.text = "Mettre à jour et réessayer"
                    b.visibility = View.VISIBLE
                } else {
                    text(R.id.sStatus, "Choisissez la qualité")
                    show(list)
                }
            }
        }.start()
    }

    private fun load(u: String) = try {
        val c = PageMedia.connect(u)
        val bytes = c.inputStream.use { it.readBytes() }
        c.disconnect()
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var s = 1
        while (o.outWidth / (s * 2) >= 320) s *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })
    } catch (e: Throwable) {
        null
    }

    /** Qualités réellement proposées par le site, de la meilleure à la plus légère. */
    private fun fromInfo(i: VideoInfo): List<Option> {
        val formats = i.formats ?: emptyList()
        val video = formats.filter { it.vcodec != "none" && it.ext != "mhtml" }
        // « height » est le grand côté pour une vidéo verticale : on raisonne sur le petit côté
        fun side(w: Int, h: Int) = if (w > 0 && h > 0) minOf(w, h) else h
        fun size(bytes: Long) = if (bytes > 0) "≈ " + android.text.format.Formatter.formatShortFileSize(this, bytes) else ""
        val audioSize = formats.filter { it.vcodec == "none" && it.acodec != "none" }
            .maxOfOrNull { maxOf(it.fileSize, it.fileSizeApproximate) } ?: 0L
        val out = ArrayList<Option>()
        val sides = video.map { side(it.width, it.height) }.filter { it > 0 }.distinct().sortedDescending()
        val picked = ArrayList<Int>()
        for (step in listOf(2160, 1440, 1080, 720, 480, 360, 240, 144)) {
            val best = sides.firstOrNull { it <= step } ?: continue
            if (!picked.contains(best)) picked.add(best)
        }
        for (s in picked.take(5)) {
            val f = video.filter { side(it.width, it.height) == s }
                .maxByOrNull { maxOf(it.fileSize, it.fileSizeApproximate) }
            var bytes = f?.let { maxOf(it.fileSize, it.fileSizeApproximate) } ?: 0L
            if (bytes > 0 && f?.acodec == "none") bytes += audioSize
            val words = when { s >= 1080 -> "Très nette"; s >= 720 -> "Nette"; s >= 480 -> "Correcte"; else -> "Économise les données" }
            out.add(Option("${s}p · $words", size(bytes), Job.VIDEO, s))
        }
        if (out.isEmpty() && (video.isNotEmpty() || i.ext == "mp4")) out.add(Option("Vidéo", "Meilleure qualité", Job.VIDEO))
        if (out.isNotEmpty()) out.add(Option("Audio seul", listOf("Ira dans Musique", size(audioSize)).filter { it.isNotEmpty() }.joinToString(" · "), Job.AUDIO))
        return out
    }

    private fun show(list: List<Option>) {
        val g = findViewById<RadioGroup>(R.id.sOptions)
        g.removeAllViews()
        // par défaut : 720p, un bon compromis entre netteté et données mobiles
        var def = list.indexOfFirst { it.kind == Job.VIDEO && it.height in 1..720 }
        if (def < 0) def = 0
        list.forEachIndexed { n, o ->
            val r = RadioButton(this)
            r.id = View.generateViewId()
            r.text = if (o.sub.isEmpty()) o.label else o.label + "\n" + o.sub
            r.textSize = 14f
            r.setTextColor(tc(R.attr.zText))
            r.minHeight = dp(54f).toInt()
            r.buttonTintList = android.content.res.ColorStateList.valueOf(tc(R.attr.zAccent))
            r.tag = n
            g.addView(r, RadioGroup.LayoutParams(RadioGroup.LayoutParams.MATCH_PARENT, RadioGroup.LayoutParams.WRAP_CONTENT))
            if (n == def) g.check(r.id)
        }
        val b = findViewById<TextView>(R.id.sGo)
        b.text = "Télécharger"
        b.visibility = View.VISIBLE
    }

    private fun askThenGo() {
        if (options.isEmpty()) { analyse(retry = true); return }
        val need = ArrayList<String>()
        if (Build.VERSION.SDK_INT <= 28) need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (Build.VERSION.SDK_INT >= 33) need.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = need.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) go() else permission.launch(missing.toTypedArray())
    }

    private fun go() {
        if (Build.VERSION.SDK_INT <= 28 && ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED) {
            text(R.id.sStatus, "Sans accès au stockage, rien ne peut être enregistré.")
            return
        }
        val g = findViewById<RadioGroup>(R.id.sOptions)
        val n = g.findViewById<View>(g.checkedRadioButtonId)?.tag as? Int ?: return
        val o = options.getOrNull(n) ?: return
        DownloadService.start(this, Job(System.currentTimeMillis().toString(), url, mediaName, o.kind, o.height, o.direct,
            referer = web?.referer ?: "", ua = web?.ua ?: ""))
        Toast.makeText(this, "Téléchargement lancé", Toast.LENGTH_SHORT).show()
        finish()
    }
}
