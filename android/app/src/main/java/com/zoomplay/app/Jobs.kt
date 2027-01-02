package com.zoomplay.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject

/** Un téléchargement. */
class Job(
    val id: String,
    val url: String,
    var title: String,
    val kind: Int,
    val height: Int = 0,
    val direct: String = "",
    var status: Int = WAITING,
    var progress: Int = 0,
    var message: String = "",
    var uri: String = "",
    /** Rempli pour un média repéré par le navigateur : page d'origine et identité du navigateur. */
    val referer: String = "",
    val ua: String = ""
) {
    companion object {
        const val VIDEO = 0
        const val AUDIO = 1
        const val PHOTO = 2
        const val WAITING = 0
        const val RUNNING = 1
        const val DONE = 2
        const val FAILED = 3
    }

    fun json(): JSONObject = JSONObject().put("id", id).put("url", url).put("title", title).put("kind", kind)
        .put("height", height).put("direct", direct).put("status", status).put("progress", progress)
        .put("message", message).put("uri", uri)
        .put("referer", referer).put("ua", ua)
}

/** Liste des téléchargements, gardée même quand l'application se ferme. */
object Jobs {
    private var list: MutableList<Job>? = null
    private val main = Handler(Looper.getMainLooper())
    private val listeners = ArrayList<() -> Unit>()

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("zoomplay_downloads", Context.MODE_PRIVATE)

    @Synchronized
    fun all(ctx: Context): MutableList<Job> {
        list?.let { return it }
        val out = ArrayList<Job>()
        try {
            val a = JSONArray(prefs(ctx).getString("jobs", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val j = Job(o.getString("id"), o.getString("url"), o.getString("title"), o.getInt("kind"),
                    o.optInt("height"), o.optString("direct"), o.optInt("status"), o.optInt("progress"),
                    o.optString("message"), o.optString("uri"), o.optString("referer"), o.optString("ua"))
                // l'application a été fermée pendant ce téléchargement
                if (j.status == Job.RUNNING || j.status == Job.WAITING) { j.status = Job.FAILED; j.message = "Interrompu" }
                out.add(j)
            }
        } catch (e: Exception) {
        }
        list = out
        return out
    }

    @Synchronized
    fun snapshot(ctx: Context): List<Job> = ArrayList(all(ctx))

    @Synchronized
    fun find(ctx: Context, id: String): Job? = all(ctx).firstOrNull { it.id == id }

    @Synchronized
    fun add(ctx: Context, j: Job) {
        all(ctx).add(0, j)
        while (all(ctx).size > 60) all(ctx).removeAt(all(ctx).size - 1)
        changed(ctx)
    }

    @Synchronized
    fun remove(ctx: Context, id: String) {
        all(ctx).removeAll { it.id == id }
        changed(ctx)
    }

    @Synchronized
    fun changed(ctx: Context, save: Boolean = true) {
        if (save) {
            val a = JSONArray()
            all(ctx).forEach { a.put(it.json()) }
            prefs(ctx).edit().putString("jobs", a.toString()).apply()
        }
        main.post { ArrayList(listeners).forEach { it() } }
    }

    fun listen(l: () -> Unit) { if (!listeners.contains(l)) listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }
}
