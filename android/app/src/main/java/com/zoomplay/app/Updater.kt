package com.zoomplay.app

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Mise à jour de Zoomplay depuis ses versions publiées sur GitHub. */
object Updater {
    class Release(val code: Int, val url: String, val size: Long)
    enum class State { NONE, AVAILABLE, DOWNLOADING, READY, FAILED }

    var state = State.NONE
        private set
    var release: Release? = null
        private set
    var percent = 0
        private set

    /** L'utilisateur a appuyé sur le bouton : ouvrir l'installation dès que le fichier est là. */
    var wantInstall = false

    var listener: (() -> Unit)? = null

    private const val EVERY = 60 * 60 * 1000L
    private val ui = Handler(Looper.getMainLooper())
    private var lastCheck = 0L

    private fun installedCode(ctx: Context): Long =
        PackageInfoCompat.getLongVersionCode(ctx.packageManager.getPackageInfo(ctx.packageName, 0))

    private fun dir(ctx: Context) = File(ctx.cacheDir, "update")

    private fun apk(ctx: Context, r: Release) = File(dir(ctx), "Zoomplay-${r.code}.apk")

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.setRequestProperty("User-Agent", "Zoomplay")
        if (c.responseCode != 200) {
            c.disconnect()
            throw java.io.IOException("HTTP ${c.responseCode}")
        }
        return c
    }

    private fun latest(ctx: Context): Release? {
        val c = open(ctx.getString(R.string.update_url))
        val j = try {
            JSONObject(c.inputStream.bufferedReader().readText())
        } finally {
            c.disconnect()
        }
        // étiquette « v1.N » : N est aussi le versionCode de l'APK
        val code = j.getString("tag_name").substringAfterLast('.').toIntOrNull() ?: return null
        val wanted = if (Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a") "Zoomplay-leger.apk" else "Zoomplay.apk"
        val assets = j.getJSONArray("assets")
        val byName = (0 until assets.length()).map { assets.getJSONObject(it) }.associateBy { it.getString("name") }
        val a = byName[wanted] ?: byName["Zoomplay.apk"] ?: return null
        return Release(code, a.getString("browser_download_url"), a.getLong("size"))
    }

    /** Regarde s'il existe une version plus récente. [done] reçoit une phrase à afficher. */
    fun check(ctx: Context, force: Boolean = false, done: ((String) -> Unit)? = null) {
        val app = ctx.applicationContext
        if (state == State.DOWNLOADING) return
        val now = System.currentTimeMillis()
        if (!force && lastCheck != 0L && now - lastCheck < EVERY) return
        lastCheck = now
        Thread {
            var found: Release? = null
            var failed = false
            try {
                found = latest(app)
            } catch (e: Exception) {
                android.util.Log.w("Zoomplay", "vérification de mise à jour", e)
                failed = true
            }
            ui.post {
                if (failed) {
                    lastCheck = 0L
                    done?.invoke("Vérification impossible, vérifiez la connexion")
                    return@post
                }
                if (state == State.DOWNLOADING) return@post
                val r = found
                if (r != null && r.code > installedCode(app)) {
                    release = r
                    state = if (apk(app, r).length() == r.size) State.READY else State.AVAILABLE
                    done?.invoke("Version 1.${r.code} disponible : appuyez sur le bouton en haut")
                } else {
                    release = null
                    state = State.NONE
                    dir(app).deleteRecursively()
                    done?.invoke("Zoomplay est à jour")
                }
                listener?.invoke()
            }
        }.start()
    }

    fun download(ctx: Context) {
        val app = ctx.applicationContext
        val r = release ?: return
        if (state == State.DOWNLOADING) return
        state = State.DOWNLOADING
        percent = 0
        listener?.invoke()
        Thread {
            var ok = false
            try {
                dir(app).deleteRecursively()
                dir(app).mkdirs()
                val part = File(dir(app), "telechargement.part")
                val c = open(r.url)
                try {
                    c.inputStream.use { input ->
                        part.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                total += n
                                val p = if (r.size > 0) (total * 100 / r.size).toInt().coerceIn(0, 100) else 0
                                if (p != percent) {
                                    percent = p
                                    ui.post { listener?.invoke() }
                                }
                            }
                        }
                    }
                } finally {
                    c.disconnect()
                }
                ok = part.length() == r.size && part.renameTo(apk(app, r))
            } catch (e: Exception) {
                android.util.Log.w("Zoomplay", "téléchargement de la mise à jour", e)
            }
            ui.post {
                state = if (ok) State.READY else State.FAILED
                listener?.invoke()
            }
        }.start()
    }

    /** L'écran d'installation d'Android ; Android refuse tout APK signé avec une autre clé. */
    fun installIntent(ctx: Context): Intent? {
        val r = release ?: return null
        val f = apk(ctx, r)
        if (f.length() != r.size) {
            state = State.AVAILABLE
            listener?.invoke()
            return null
        }
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".update", f)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
