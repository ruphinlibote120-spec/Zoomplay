package com.zoomplay.app

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.mapper.VideoInfo
import java.io.File

/** Liens partagés : quel site, et ce qu'on peut en dire. */
object Links {
    private val re = Regex("https?://[^\\s\"'<>]+")

    fun first(text: String?): String? = text?.let { re.find(it)?.value?.trimEnd('.', ',', ')', ']') }

    /** Le lien désigne clairement une vidéo. */
    fun isVideo(url: String): Boolean {
        val u = url.lowercase()
        return platform(url) == "YouTube" || listOf("/video", "/reel", "/shorts", "/spotlight", "/watch", "fb.watch", "/share/v/", "vm.tiktok", "vt.tiktok")
            .any { u.contains(it) }
    }

    fun platform(url: String): String {
        val h = (android.net.Uri.parse(url).host ?: "").lowercase()
        fun on(vararg d: String) = d.any { h == it || h.endsWith(".$it") }
        return when {
            on("youtube.com", "youtu.be") -> "YouTube"
            on("tiktok.com") -> "TikTok"
            on("snapchat.com") -> "Snapchat"
            on("facebook.com", "fb.watch", "fb.com") -> "Facebook"
            on("instagram.com") -> "Instagram"
            on("x.com", "twitter.com") -> "X"
            else -> h.removePrefix("www.")
        }
    }
}

/** Moteur de téléchargement (yt-dlp), mis à jour sur le téléphone. */
object Engine {
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("zoomplay_engine", Context.MODE_PRIVATE)

    @Synchronized
    fun init(ctx: Context) {
        YoutubeDL.getInstance().init(ctx.applicationContext)
        FFmpeg.getInstance().init(ctx.applicationContext)
    }

    fun versionLabel(ctx: Context): String = try {
        YoutubeDL.getInstance().version(ctx.applicationContext)?.let { "moteur du $it" } ?: "moteur d'origine"
    } catch (e: Exception) {
        "moteur d'origine"
    }

    /**
     * Les sites changent souvent : on prend la version la plus récente du moteur,
     * au premier usage puis toutes les 12 heures. Sans connexion, on garde l'actuelle.
     */
    @Synchronized
    fun update(ctx: Context, force: Boolean): String {
        val p = prefs(ctx)
        if (!force && System.currentTimeMillis() - p.getLong("checked", 0L) < 12 * 3600_000L) return "Moteur à jour"
        return try {
            init(ctx)
            val st = YoutubeDL.getInstance().updateYoutubeDL(ctx.applicationContext, YoutubeDL.UpdateChannel.NIGHTLY)
            p.edit().putLong("checked", System.currentTimeMillis()).apply()
            if (st == YoutubeDL.UpdateStatus.DONE) "Moteur mis à jour" else "Le moteur est déjà à jour"
        } catch (e: Exception) {
            android.util.Log.w("Zoomplay", "mise à jour du moteur", e)
            "Mise à jour impossible pour le moment, vérifiez la connexion"
        }
    }

    private fun request(url: String, referer: String = "", ua: String = "") = YoutubeDLRequest(url).apply {
        if (referer.isNotEmpty()) addOption("--referer", referer)
        if (ua.isNotEmpty()) addOption("--user-agent", ua)
        addOption("--no-playlist")
        addOption("--socket-timeout", 25)
        addOption("--retries", 3)
    }

    fun info(ctx: Context, url: String, referer: String = "", ua: String = ""): VideoInfo {
        init(ctx)
        return YoutubeDL.getInstance().getInfo(request(url, referer, ua))
    }

    /** Télécharge dans [dir] et rend le fichier obtenu. */
    fun download(ctx: Context, job: Job, dir: File, onProgress: (Int) -> Unit): File {
        init(ctx)
        val r = request(job.url, job.referer, job.ua)
        r.addOption("--no-mtime")
        // média repéré par le navigateur : son adresse ne dit rien, on garde le titre de la page
        val name = if (job.referer.isEmpty()) "%(title).100B" else fileName(job.title).replace("%", "%%")
        r.addOption("-o", dir.absolutePath + "/$name.%(ext)s")
        if (job.kind == Job.AUDIO) {
            r.addOption("-f", "ba/b")
            r.addOption("-x")
            r.addOption("--audio-format", "m4a")
            r.addOption("--embed-metadata")
        } else {
            val h = if (job.height > 0) job.height else 2160
            r.addOption("-f", "bv*+ba/b")
            r.addOption("-S", "res:$h,vcodec:h264,acodec:m4a")
            r.addOption("--merge-output-format", "mp4")
        }
        YoutubeDL.getInstance().execute(r, job.id) { p, _, _ -> if (p >= 0) onProgress(p.toInt()) }
        return dir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
            ?.maxByOrNull { it.length() }
            ?: throw IllegalStateException("Aucun fichier reçu")
    }

    /** Un titre utilisable comme nom de fichier. */
    fun fileName(title: String): String = title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
        .replace(Regex("\\.(jpe?g|png|webp|gif|mp4|m4a|mp3)$", RegexOption.IGNORE_CASE), "")
        .trim().trimStart('.').take(60).trim().ifEmpty { "Media" }

    fun cancel(id: String) {
        try { YoutubeDL.getInstance().destroyProcessById(id) } catch (e: Exception) {}
    }

    /** Vrai si le refus vient du contenu lui-même : réessayer ne servira à rien. */
    fun isFinal(msg: String): Boolean {
        val m = msg.lowercase()
        return listOf("private video", "private account", "login required", "log in", "members-only", "members only",
            "drm", "video unavailable", "has been removed", "unsupported url").any { m.contains(it) }
    }

    /** La ligne d'erreur du moteur, pour pouvoir nous la signaler. */
    fun detail(e: Throwable): String {
        val lines = (e.message ?: e.javaClass.simpleName).lines().filter { it.isNotBlank() }
        return (lines.lastOrNull { it.startsWith("ERROR") } ?: lines.lastOrNull() ?: "").take(160)
    }

    fun explain(e: Throwable): String {
        val m = (e.message ?: "").lowercase()
        return when {
            m.contains("not a bot") -> "YouTube demande une connexion (contrôle anti-robot). Réessayez plus tard ou avec une autre connexion."
            m.contains("drm") -> "Cette vidéo est protégée : elle ne peut pas être téléchargée."
            m.contains("private") || m.contains("login") || m.contains("log in") || m.contains("members") || m.contains("cookies") ->
                "Contenu privé ou réservé aux membres : il ne peut pas être téléchargé."
            m.contains("unsupported url") -> "Ce lien n'est pas pris en charge."
            m.contains("unavailable") || m.contains("removed") || m.contains("404") -> "Cette vidéo n'est plus disponible."
            m.contains("resolve") || m.contains("timed out") || m.contains("network") || m.contains("unreachable") ->
                "Pas de connexion, ou connexion trop lente."
            m.contains("no space") -> "Il n'y a plus assez de place sur le téléphone."
            else -> "Le site a refusé ou a changé. Mettez le moteur à jour et réessayez."
        }
    }
}
