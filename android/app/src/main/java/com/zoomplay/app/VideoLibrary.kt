package com.zoomplay.app

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject

data class Video(
    val id: Long, val title: String, val durationMs: Long, val size: Long,
    val dateAdded: Long, val folder: String
) {
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
}

/** Vidéos du téléphone et endroit où chacune a été arrêtée. */
object VideoLibrary {
    fun scan(ctx: Context): List<Video> {
        val out = ArrayList<Video>()
        @Suppress("DEPRECATION")
        val where = if (Build.VERSION.SDK_INT >= 29) MediaStore.Video.Media.RELATIVE_PATH else MediaStore.Video.Media.DATA
        val proj = arrayOf(
            MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE, MediaStore.Video.Media.DATE_ADDED, where
        )
        try {
            ctx.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, proj, null, null,
                "${MediaStore.Video.Media.DATE_ADDED} DESC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val raw = c.getString(5) ?: ""
                    var folder = if (Build.VERSION.SDK_INT >= 29) raw
                    else raw.substringBeforeLast('/', "").removePrefix("/storage/emulated/0/")
                    folder = folder.trim('/').ifEmpty { "Racine" }
                    val name = c.getString(1) ?: "Vidéo"
                    out.add(Video(c.getLong(0), name.substringBeforeLast('.', name), c.getLong(2), c.getLong(3), c.getLong(4), folder))
                }
            }
        } catch (e: Exception) {
            // permission refusée : liste vide
        }
        return out
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("zoomplay_video", Context.MODE_PRIVATE)

    /** id -> [position, durée, date de dernière lecture] */
    fun positions(ctx: Context): Map<Long, LongArray> {
        val out = HashMap<Long, LongArray>()
        try {
            val o = JSONObject(prefs(ctx).getString("pos", "{}") ?: "{}")
            for (k in o.keys()) {
                val id = k.toLongOrNull() ?: continue
                val a = o.getJSONArray(k)
                out[id] = longArrayOf(a.getLong(0), a.getLong(1), a.getLong(2))
            }
        } catch (e: Exception) {
        }
        return out
    }

    fun savePosition(ctx: Context, id: Long, pos: Long, dur: Long) {
        if (id < 0 || dur <= 0) return
        val o = try { JSONObject(prefs(ctx).getString("pos", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        // presque terminée ou à peine commencée : rien à reprendre
        if (pos < 5_000 || pos > dur * 95 / 100) o.remove(id.toString())
        else o.put(id.toString(), JSONArray().put(pos).put(dur).put(System.currentTimeMillis()))
        prefs(ctx).edit().putString("pos", o.toString()).apply()
    }
}
