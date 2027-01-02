package com.zoomplay.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.util.concurrent.Executors

/** Télécharge en arrière-plan, un fichier après l'autre, puis range dans Musique, Vidéos ou Photos. */
class DownloadService : Service() {
    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTIF = 77
        private const val DONE_NOTIF = 78
        private const val RUN = "run"
        private const val CANCEL = "cancel"

        fun start(ctx: Context, job: Job) {
            Jobs.add(ctx, job)
            ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java).setAction(RUN).putExtra("id", job.id))
        }

        fun cancel(ctx: Context, id: String) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java).setAction(CANCEL).putExtra("id", id))
        }
    }

    private val pool = Executors.newSingleThreadExecutor()
    private val cancelled = java.util.Collections.synchronizedSet(HashSet<String>())
    private val pending = java.util.concurrent.atomic.AtomicInteger(0)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Téléchargements", NotificationManager.IMPORTANCE_LOW))
        val n = notification("Téléchargement", 0, true)
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(NOTIF, n)
        val id = intent?.getStringExtra("id")
        if (id != null && intent.action == CANCEL) {
            cancelled.add(id)
            Engine.cancel(id)
            Jobs.find(this, id)?.let { it.status = Job.FAILED; it.message = "Annulé"; Jobs.changed(this) }
        } else if (id != null) {
            cancelled.remove(id)
            pending.incrementAndGet()
            pool.execute {
                try { run(id) } finally { if (pending.decrementAndGet() == 0) finishService() }
            }
            return START_NOT_STICKY
        }
        if (pending.get() == 0) finishService()
        return START_NOT_STICKY
    }

    private fun finishService() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun openApp() = PendingIntent.getActivity(
        this, 5, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_PAGE, 2)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun notification(title: String, progress: Int, ongoing: Boolean, id: String? = null): Notification {
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentIntent(openApp())
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
        if (ongoing) b.setProgress(100, progress, progress <= 0)
        if (id != null) {
            val stop = PendingIntent.getService(
                this, 6, Intent(this, DownloadService::class.java).setAction(CANCEL).putExtra("id", id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            b.addAction(0, "Annuler", stop)
        }
        return b.build()
    }

    private fun run(id: String) {
        val job = Jobs.find(this, id) ?: return
        if (cancelled.contains(id)) return
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val dir = File(cacheDir, "dl/$id")
        dir.deleteRecursively()
        dir.mkdirs()
        job.status = Job.RUNNING
        job.progress = 0
        job.message = ""
        Jobs.changed(this)
        nm.notify(NOTIF, notification(job.title, 0, true, id))
        var last = 0L
        val progress = { p: Int ->
            val now = System.currentTimeMillis()
            if (now - last > 700 && !cancelled.contains(id)) {
                last = now
                job.progress = p.coerceIn(0, 100)
                Jobs.changed(this, false)
                nm.notify(NOTIF, notification(job.title, job.progress, true, id))
            }
        }
        try {
            val file = if (job.direct.isNotEmpty()) fetch(job, dir, progress) else engine(job, dir, progress)
            if (cancelled.contains(id)) throw InterruptedException()
            job.uri = publish(file, job.kind).toString()
            job.status = Job.DONE
            job.progress = 100
            nm.notify(DONE_NOTIF, notification("Téléchargé : " + job.title, 100, false))
        } catch (e: Exception) {
            android.util.Log.w("Zoomplay", "téléchargement ${job.url}", e)
            job.status = Job.FAILED
            job.message = if (cancelled.contains(id)) "Annulé" else Engine.explain(e)
        } finally {
            dir.deleteRecursively()
            Jobs.changed(this)
        }
    }

    /** En cas d'échec qui ressemble à un site qui a changé : mise à jour du moteur puis un second essai. */
    private fun engine(job: Job, dir: File, progress: (Int) -> Unit): File {
        Engine.update(applicationContext, force = false)
        return try {
            Engine.download(applicationContext, job, dir, progress)
        } catch (e: Exception) {
            if (cancelled.contains(job.id) || Engine.isFinal(e.message ?: "")) throw e
            Engine.update(applicationContext, force = true)
            Engine.download(applicationContext, job, dir, progress)
        }
    }

    private fun fetch(job: Job, dir: File, progress: (Int) -> Unit): File {
        val c = open(job)
        try {
            if (c.responseCode !in 200..299) throw IllegalStateException("HTTP " + c.responseCode)
            val type = (c.contentType ?: "").substringBefore(';').trim().lowercase()
            // une page d'erreur à la place du fichier
            if (type.startsWith("text/")) throw IllegalStateException("Le site n'a pas envoyé le fichier")
            val kind = when (job.kind) { Job.AUDIO -> WebMedia.AUDIO; Job.PHOTO -> WebMedia.IMAGE; else -> WebMedia.VIDEO }
            val ext = WebMedia.extension(job.direct, kind)
                ?: MimeTypeMap.getSingleton().getExtensionFromMimeType(type)?.takeIf { it != "bin" }
                ?: when (job.kind) { Job.PHOTO -> "jpg"; Job.AUDIO -> "mp3"; else -> "mp4" }
            val out = File(dir, Engine.fileName(job.title) + "." + ext)
            val total = c.contentLengthLong
            var got = 0L
            c.inputStream.use { input ->
                out.outputStream().use { o ->
                    val buf = ByteArray(65536)
                    while (true) {
                        if (cancelled.contains(job.id)) throw InterruptedException()
                        val n = input.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        got += n
                        if (total > 0) progress((got * 100 / total).toInt())
                    }
                }
            }
            return out
        } finally {
            c.disconnect()
        }
    }

    /** Comme un navigateur : page d'origine et cookies du site, recalculés à chaque redirection. */
    private fun open(job: Job): java.net.HttpURLConnection {
        if (job.referer.isEmpty()) return PageMedia.connect(job.direct)
        var url = job.direct
        for (hop in 0 until 8) {
            val c = PageMedia.connect(url)
            c.instanceFollowRedirects = false
            c.setRequestProperty("Referer", job.referer)
            if (job.ua.isNotEmpty()) c.setRequestProperty("User-Agent", job.ua)
            android.webkit.CookieManager.getInstance().getCookie(url)?.let { c.setRequestProperty("Cookie", it) }
            val next = if (c.responseCode in 300..399) c.getHeaderField("Location") else null
            if (next == null) return c
            c.disconnect()
            url = java.net.URL(java.net.URL(url), next).toString()
        }
        throw IllegalStateException("Trop de redirections")
    }

    /** Copie le fichier dans la bibliothèque du téléphone : Music, Movies ou Pictures / Zoomplay. */
    private fun publish(file: File, kind: Int): Uri {
        val ext = file.extension.lowercase()
        val fallback = when (kind) { Job.AUDIO -> "audio/mp4"; Job.PHOTO -> "image/jpeg"; else -> "video/mp4" }
        var mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: fallback
        // le téléphone refuse de ranger un son sous un type vidéo, et inversement
        val family = fallback.substringBefore('/') + "/"
        if (!mime.startsWith(family)) mime = fallback
        val root = when (kind) { Job.AUDIO -> Environment.DIRECTORY_MUSIC; Job.PHOTO -> Environment.DIRECTORY_PICTURES; else -> Environment.DIRECTORY_MOVIES }
        val collection = when (kind) {
            Job.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            Job.PHOTO -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            else -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        val v = ContentValues()
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime)
        if (Build.VERSION.SDK_INT >= 29) {
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, "$root/Zoomplay")
            v.put(MediaStore.MediaColumns.IS_PENDING, 1)
            val uri = contentResolver.insert(collection, v) ?: throw IllegalStateException("Enregistrement impossible")
            try {
                contentResolver.openOutputStream(uri)!!.use { o -> file.inputStream().use { it.copyTo(o) } }
            } catch (e: Exception) {
                contentResolver.delete(uri, null, null)
                throw e
            }
            v.clear()
            v.put(MediaStore.MediaColumns.IS_PENDING, 0)
            contentResolver.update(uri, v, null, null)
            return uri
        }
        @Suppress("DEPRECATION")
        val folder = File(Environment.getExternalStoragePublicDirectory(root), "Zoomplay")
        folder.mkdirs()
        var out = File(folder, file.name)
        var i = 2
        while (out.exists()) out = File(folder, file.nameWithoutExtension + " ($i)." + ext).also { i++ }
        file.copyTo(out)
        @Suppress("DEPRECATION")
        v.put(MediaStore.MediaColumns.DATA, out.absolutePath)
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, out.name)
        val uri = contentResolver.insert(collection, v)
        MediaScannerConnection.scanFile(this, arrayOf(out.absolutePath), arrayOf(mime), null)
        return uri ?: Uri.fromFile(out)
    }

    override fun onDestroy() {
        pool.shutdownNow()
        super.onDestroy()
    }
}
