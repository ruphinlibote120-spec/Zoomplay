package com.zoomplay.app

import java.net.HttpURLConnection
import java.net.URL

/** Solution de secours (surtout pour les photos) : le média public annoncé par la page. */
object PageMedia {
    class Found(val title: String, val video: String?, val image: String?)

    private const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    fun connect(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.connectTimeout = 20_000
        c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept-Language", "fr,en;q=0.8")
        return c
    }

    fun find(url: String): Found? {
        return try {
            val c = connect(url)
            try {
                val type = (c.contentType ?: "").lowercase()
                if (c.responseCode !in 200..299) return null
                val name = URL(url).path.substringAfterLast('/').ifEmpty { "Média" }
                if (type.startsWith("image/")) return Found(name, null, url)
                if (type.startsWith("video/")) return Found(name, url, null)
                val bytes = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16384)
                c.inputStream.use { s ->
                    while (bytes.size() < 3_000_000) {
                        val n = s.read(buf)
                        if (n < 0) break
                        bytes.write(buf, 0, n)
                    }
                }
                parse(bytes.toString("UTF-8"))
            } finally {
                c.disconnect()
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun parse(html: String): Found? {
        val meta = HashMap<String, String>()
        val tag = Regex("<meta\\s[^>]*>", RegexOption.IGNORE_CASE)
        val key = Regex("(?:property|name)\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
        val value = Regex("content\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')", RegexOption.IGNORE_CASE)
        for (m in tag.findAll(html)) {
            val k = key.find(m.value)?.groupValues?.get(1)?.lowercase() ?: continue
            val v = value.find(m.value) ?: continue
            val text = unescape(v.groupValues[1].ifEmpty { v.groupValues[2] })
            if (text.isNotEmpty() && !meta.containsKey(k)) meta[k] = text
        }
        val video = listOf("og:video:secure_url", "og:video:url", "og:video")
            .mapNotNull { meta[it] }.firstOrNull { it.startsWith("https://") && it.substringBefore('?').contains(".mp4") }
        val image = listOf("og:image:secure_url", "og:image", "twitter:image")
            .mapNotNull { meta[it] }.firstOrNull { it.startsWith("https://") }
        if (video == null && image == null) return null
        return Found(meta["og:title"] ?: "Média", video, image)
    }

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
        .replace("&#x27;", "'").replace("&#x2F;", "/").replace("&#064;", "@").replace("&lt;", "<").replace("&gt;", ">")
}
