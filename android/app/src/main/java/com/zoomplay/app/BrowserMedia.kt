package com.zoomplay.app

import android.net.Uri

/** Un son, une vidéo ou une image repéré dans la page ouverte par le navigateur. */
class WebMedia(val url: String, val kind: String, val referer: String, val ua: String, val title: String) {
    companion object {
        const val VIDEO = "video"
        const val AUDIO = "audio"
        const val STREAM = "stream" // liste de lecture HLS ou DASH : le moteur assemble les morceaux
        const val IMAGE = "image"

        /** Passé du navigateur à la fenêtre de téléchargement, sans sortir de l'application. */
        var pending: WebMedia? = null

        private val video = listOf("mp4", "m4v", "webm", "mov", "mkv", "3gp")
        private val audio = listOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac")
        private val image = listOf("jpg", "jpeg", "png", "gif", "webp")

        /** Type d'après l'adresse seule ; null si ce n'est pas un média (ou un simple morceau de flux). */
        fun kindOf(url: String): String? {
            if (!url.startsWith("http://") && !url.startsWith("https://")) return null
            val u = Uri.parse(url)
            val host = (u.host ?: "").lowercase()
            // YouTube envoie ses vidéos en morceaux inutilisables seuls : le moteur part de l'adresse de la page
            if (host == "googlevideo.com" || host.endsWith(".googlevideo.com")) return null
            val q = (u.encodedQuery ?: "").lowercase()
            if (q.contains("bytestart=") || q.contains("byteend=")) return null
            val ext = (u.path ?: "").substringAfterLast('/').substringAfterLast('.', "").lowercase()
            return when {
                ext == "m3u8" || ext == "mpd" -> STREAM
                ext in video -> VIDEO
                ext in audio -> AUDIO
                q.contains("mime_type=video") -> VIDEO
                q.contains("mime_type=audio") -> AUDIO
                else -> null
            }
        }

        fun extension(url: String, kind: String): String? {
            val ext = (Uri.parse(url).path ?: "").substringAfterLast('/').substringAfterLast('.', "").lowercase()
            val ok = when (kind) { VIDEO -> video; AUDIO -> audio; IMAGE -> image; else -> emptyList() }
            return ext.takeIf { it in ok }
        }

        /** La page elle-même est celle d'une vidéo, que le moteur sait analyser. */
        fun isVideoPage(url: String): Boolean {
            val u = Uri.parse(url)
            val host = (u.host ?: "").lowercase()
            val path = u.path ?: ""
            fun on(vararg d: String) = d.any { host == it || host.endsWith(".$it") }
            fun has(re: String) = Regex(re).containsMatchIn(path)
            return when {
                on("youtu.be") -> path.length > 1
                on("youtube.com") -> (path == "/watch" && u.getQueryParameter("v") != null) || has("^/(shorts|live)/.+")
                on("fb.watch") -> path.length > 1
                on("facebook.com") -> has("/videos/|^/reel/|^/share/[vr]/") ||
                    ((path == "/watch" || path == "/watch/") && u.getQueryParameter("v") != null)
                on("vm.tiktok.com", "vt.tiktok.com") -> path.length > 1
                on("tiktok.com") -> has("/video/|/photo/")
                on("instagram.com") -> has("^/(reel|reels|p|tv)/.+")
                on("snapchat.com") -> has("^/(spotlight|t)/.+|/spotlight/")
                on("x.com", "twitter.com") -> has("/status/\\d+")
                on("dailymotion.com") -> has("^/video/")
                on("dai.ly") -> path.length > 1
                on("vimeo.com") -> has("^/\\d+")
                else -> false
            }
        }
    }
}

/** Sites proposés en raccourci dans le navigateur. */
object Sites {
    val all = listOf(
        "YouTube" to "https://m.youtube.com/",
        "Facebook" to "https://m.facebook.com/watch/",
        "TikTok" to "https://www.tiktok.com/",
        "Instagram" to "https://www.instagram.com/",
        "Snapchat" to "https://www.snapchat.com/spotlight",
        "Dailymotion" to "https://www.dailymotion.com/",
        "X" to "https://x.com/",
        "Google" to "https://www.google.com/"
    )

    /** Ce que l'utilisateur a tapé : une adresse, ou des mots à chercher. */
    fun address(typed: String): String {
        val t = typed.trim()
        if (t.startsWith("http://", true) || t.startsWith("https://", true)) return t
        val host = t.substringBefore('/').substringBefore('?')
        val looksLikeHost = !t.contains(' ') && Regex("^[\\p{L}\\p{N}.-]+\\.[\\p{L}]{2,}(:\\d+)?$").matches(host)
        return if (looksLikeHost) "https://$t" else "https://www.google.com/search?q=" + Uri.encode(t)
    }

    /** Deux rangées de raccourcis. */
    fun tiles(ctx: android.content.Context, box: android.widget.LinearLayout, open: (String) -> Unit) {
        box.removeAllViews()
        box.orientation = android.widget.LinearLayout.VERTICAL
        all.chunked(4).forEach { line ->
            val row = android.widget.LinearLayout(ctx)
            line.forEach { (name, url) ->
                val t = android.widget.TextView(ctx)
                t.text = name
                t.textSize = 12.5f
                t.maxLines = 1
                t.gravity = android.view.Gravity.CENTER
                t.setTextColor(ctx.tc(R.attr.zText))
                t.setBackgroundResource(R.drawable.bg_pill)
                t.isClickable = true
                t.isFocusable = true
                t.setOnClickListener { open(url) }
                val lp = android.widget.LinearLayout.LayoutParams(0, ctx.dp(44f).toInt(), 1f)
                lp.setMargins(ctx.dp(3f).toInt(), ctx.dp(3f).toInt(), ctx.dp(3f).toInt(), ctx.dp(3f).toInt())
                row.addView(t, lp)
            }
            box.addView(row)
        }
    }
}
