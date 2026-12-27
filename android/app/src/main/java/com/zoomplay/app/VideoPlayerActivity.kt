package com.zoomplay.app

import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.ContentUris
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Rational
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.PopupMenu
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import android.view.View
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.abs

/** Lecteur vidéo : gestes (dont avance et zoom), vitesse, sous-titres, format, image dans l'image, verrouillage. */
class VideoPlayerActivity : AppCompatActivity() {
    private lateinit var player: ExoPlayer
    private lateinit var view: PlayerView
    private lateinit var controls: View
    private lateinit var unlock: View
    private lateinit var hint: TextView
    private lateinit var seek: SeekBar
    private lateinit var time: TextView
    private lateinit var btnPlay: ImageButton
    private val ui = Handler(Looper.getMainLooper())
    private var locked = false
    private var dragging = false
    private var format = 0
    private var oriented = false
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    /** Un choix de fichier est ouvert : on ne passe ni en petite fenêtre ni en son seul. */
    private var picking = false
    private var handingOver = false

    private val prefs by lazy { getSharedPreferences("zoomplay_video", MODE_PRIVATE) }
    private var skip: Int
        get() = prefs.getInt("skip", 10)
        set(v) { prefs.edit().putInt("skip", v).apply() }
    /** En quittant la vidéo : 0 petite fenêtre, 1 continuer le son, 2 pause. */
    private var onLeave: Int
        get() = prefs.getInt("leave", 0)
        set(v) { prefs.edit().putInt("leave", v).apply() }

    private var subsKey = ""
    private val subsPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        picking = false
        if (u != null) addSubtitles(u)
        immersive()
    }

    private val hide = Runnable { if (player.isPlaying && !dragging) showControls(false) }
    private val hideHint = Runnable { hint.visibility = View.GONE }
    private val ticker = object : Runnable {
        override fun run() {
            val d = player.duration
            if (d > 0 && !dragging) {
                seek.progress = (player.currentPosition * 1000 / d).toInt()
                time.setIfChanged(fmtTime(player.currentPosition) + " / " + fmtTime(d))
            }
            ui.postDelayed(this, 500)
        }
    }

    private fun currentId() = player.currentMediaItem?.mediaId?.removePrefix("v:")?.toLongOrNull() ?: -1L

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(Themes.current(Store(this)).styleRes)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_video)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        immersive()
        view = findViewById(R.id.playerView)
        controls = findViewById(R.id.controls)
        unlock = findViewById(R.id.vUnlock)
        hint = findViewById(R.id.hint)
        seek = findViewById(R.id.vSeek)
        time = findViewById(R.id.vTime)
        btnPlay = findViewById(R.id.vPlay)

        player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        view.player = player
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                btnPlay.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
                if (isPlaying) later()
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                resetZoom()
                findViewById<TextView>(R.id.vTitle).text = mediaItem?.mediaMetadata?.title ?: "Vidéo"
                val multi = player.mediaItemCount > 1
                findViewById<View>(R.id.vPrev).visibility = if (multi) View.VISIBLE else View.GONE
                findViewById<View>(R.id.vNext).visibility = if (multi) View.VISIBLE else View.GONE
            }
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (old.mediaItemIndex != new.mediaItemIndex) {
                    val id = old.mediaItem?.mediaId?.removePrefix("v:")?.toLongOrNull() ?: return
                    val dur = durations[id] ?: return
                    VideoLibrary.savePosition(this@VideoPlayerActivity, id, old.positionMs, dur)
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                val d = player.duration
                if (state == Player.STATE_READY && d > 0) durations[currentId()] = d
            }
            override fun onVideoSizeChanged(size: VideoSize) {
                if (!oriented && size.width > 0) {
                    oriented = true
                    requestedOrientation = if (size.width > size.height) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                flash("Cette vidéo ne peut pas être lue")
            }
        })
        load()
        showSkip()
        buttons()
        gestures()
        later()
    }

    private val durations = HashMap<Long, Long>()

    /** Déjà ouvert (ou en petite fenêtre) : on passe à la nouvelle vidéo demandée. */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        VideoLibrary.savePosition(this, currentId(), player.currentPosition, player.duration)
        setIntent(intent)
        oriented = false
        load()
    }

    private fun load() {
        val ids = intent.getLongArrayExtra("ids")
        val items = ArrayList<MediaItem>()
        var index = intent.getIntExtra("index", 0)
        if (ids != null) {
            val names = VideoLibrary.scan(this).associate { it.id to it.title }
            ids.forEach { id ->
                val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                items.add(item(uri, "v:$id", names[id] ?: "Vidéo"))
            }
        } else {
            val u = intent.data ?: run { finish(); return }
            var name = u.lastPathSegment ?: "Vidéo"
            try {
                contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) name = it.getString(0) ?: name
                }
            } catch (e: Exception) {
            }
            val id = if (u.authority == "media") u.lastPathSegment?.toLongOrNull() ?: -1L else -1L
            items.add(item(u, if (id >= 0) "v:$id" else u.toString(), name.substringBeforeLast('.', name)))
            index = 0
        }
        if (items.isEmpty()) { finish(); return }
        index = index.coerceIn(0, items.size - 1)
        val id = items[index].mediaId.removePrefix("v:").toLongOrNull() ?: -1L
        val start = VideoLibrary.positions(this)[id]?.get(0) ?: 0L
        player.setMediaItems(items, index, start)
        player.prepare()
        player.play()
    }

    private fun item(uri: Uri, id: String, title: String): MediaItem {
        val b = MediaItem.Builder()
            .setMediaId(id)
            .setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist("Vidéo").build())
        subtitlesOf(id)?.let { b.setSubtitleConfigurations(listOf(it)) }
        return b.build()
    }

    // ---- Sous-titres ajoutés ----

    private val subTypes = linkedMapOf(
        "srt" to MimeTypes.APPLICATION_SUBRIP, "vtt" to MimeTypes.TEXT_VTT,
        "ass" to MimeTypes.TEXT_SSA, "ssa" to MimeTypes.TEXT_SSA)

    private fun subsFile(id: String, ext: String) = File(File(filesDir, "subs"), "${id.hashCode()}.$ext")

    private fun subtitlesOf(id: String): MediaItem.SubtitleConfiguration? {
        for ((ext, mime) in subTypes) {
            val f = subsFile(id, ext)
            if (f.exists()) return MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(f))
                .setMimeType(mime)
                .setLabel("Fichier ajouté")
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
        }
        return null
    }

    /** Copie le fichier choisi (réécrit en UTF-8, pour les accents) puis reprend au même endroit. */
    private fun addSubtitles(u: Uri) {
        var name = u.lastPathSegment ?: ""
        try {
            contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) name = it.getString(0) ?: name
            }
        } catch (e: Exception) {
        }
        val ext = name.substringAfterLast('.', "").lowercase()
        val text = if (ext in subTypes) readText(this, u, 4 * 1024 * 1024) else null
        val index = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == subsKey }
        if (text == null || index == null) {
            flash("Choisissez un fichier .srt, .vtt ou .ass")
            return
        }
        subTypes.keys.forEach { subsFile(subsKey, it).delete() }
        val f = subsFile(subsKey, ext)
        f.parentFile?.mkdirs()
        f.writeText(text)
        val items = (0 until player.mediaItemCount).map { player.getMediaItemAt(it) }.toMutableList()
        val old = items[index]
        items[index] = item(old.requestMetadata.mediaUri ?: old.localConfiguration!!.uri, subsKey,
            old.mediaMetadata.title?.toString() ?: "Vidéo")
        val pos = if (index == player.currentMediaItemIndex) player.currentPosition else 0L
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
        player.setMediaItems(items, index, pos)
        player.prepare()
        player.play()
        flash("Sous-titres ajoutés")
    }

    private fun click(id: Int, f: () -> Unit) = findViewById<View>(id).setOnClickListener { f(); later() }

    private fun buttons() {
        click(R.id.vBack) { finish() }
        click(R.id.vPlay) { if (player.isPlaying) player.pause() else player.play() }
        click(R.id.vBack10) { jump(-skip * 1000L) }
        click(R.id.vFwd10) { jump(skip * 1000L) }
        findViewById<View>(R.id.vMore).setOnClickListener { moreMenu(it) }
        click(R.id.vPrev) { player.seekToPrevious() }
        click(R.id.vNext) { player.seekToNext() }
        click(R.id.vSpeed) { speedDialog() }
        click(R.id.vSubs) { tracksDialog() }
        click(R.id.vFormat) {
            format = (format + 1) % 3
            resetZoom()
            view.resizeMode = intArrayOf(
                AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
                AspectRatioFrameLayout.RESIZE_MODE_FILL)[format]
            flash(listOf("Image entière", "Zoom plein écran", "Étirée")[format])
        }
        click(R.id.vRotate) {
            oriented = true
            requestedOrientation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        val pip = Build.VERSION.SDK_INT >= 26 && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        findViewById<View>(R.id.vPip).visibility = if (pip) View.VISIBLE else View.GONE
        click(R.id.vPip) { enterPip() }
        click(R.id.vAudio) { audioOnly() }
        click(R.id.vLock) {
            locked = true
            showControls(false)
            unlock.visibility = View.VISIBLE
        }
        unlock.setOnClickListener {
            locked = false
            unlock.visibility = View.GONE
            showControls(true)
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser && player.duration > 0) time.text = fmtTime(player.duration * p / 1000) + " / " + fmtTime(player.duration)
            }
            override fun onStartTrackingTouch(s: SeekBar?) { dragging = true }
            override fun onStopTrackingTouch(s: SeekBar?) {
                if (player.duration > 0) player.seekTo(player.duration * (s?.progress ?: 0) / 1000)
                dragging = false
                later()
            }
        })
    }

    private fun jump(ms: Long) {
        val d = player.duration
        var p = player.currentPosition + ms
        p = p.coerceAtLeast(0)
        if (d > 0) p = p.coerceAtMost(d)
        player.seekTo(p)
        flash((if (ms > 0) "+" else "−") + "${abs(ms) / 1000} s")
    }

    private fun showSkip() {
        findViewById<TextView>(R.id.vBackText).text = skip.toString()
        findViewById<TextView>(R.id.vFwdText).text = skip.toString()
        findViewById<View>(R.id.vBack10).contentDescription = "Reculer de $skip secondes"
        findViewById<View>(R.id.vFwd10).contentDescription = "Avancer de $skip secondes"
    }

    private val leaveNames = arrayOf("Petite fenêtre", "Continuer le son", "Mettre en pause")

    private fun moreMenu(anchor: View) {
        ui.removeCallbacks(hide)
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "Saut avant et arrière : $skip s")
        m.menu.add(0, 2, 1, "Répéter cette vidéo").apply {
            isCheckable = true
            isChecked = player.repeatMode == Player.REPEAT_MODE_ONE
        }
        m.menu.add(0, 3, 2, "En quittant : " + leaveNames[onLeave])
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> skipDialog()
                2 -> {
                    val on = player.repeatMode != Player.REPEAT_MODE_ONE
                    player.repeatMode = if (on) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                    flash(if (on) "La vidéo sera répétée" else "Répétition désactivée")
                }
                else -> leaveDialog()
            }
            true
        }
        m.setOnDismissListener { later(); immersive() }
        m.show()
    }

    private fun skipDialog() {
        val v = intArrayOf(5, 10, 15, 30, 60)
        MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
            .setTitle("Saut avant et arrière")
            .setSingleChoiceItems(v.map { "$it secondes" }.toTypedArray(), v.indexOf(skip)) { d, i ->
                skip = v[i]
                showSkip()
                d.dismiss()
                immersive()
            }
            .show()
    }

    private fun leaveDialog() {
        MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
            .setTitle("Quand vous quittez la vidéo")
            .setSingleChoiceItems(leaveNames, onLeave) { d, i ->
                onLeave = i
                d.dismiss()
                immersive()
            }
            .show()
    }

    // ---- Zoom à deux doigts ----

    private fun applyZoom() {
        val s = view.videoSurfaceView ?: return
        val maxX = s.width * (zoom - 1f) / 2f
        val maxY = s.height * (zoom - 1f) / 2f
        panX = panX.coerceIn(-maxX, maxX)
        panY = panY.coerceIn(-maxY, maxY)
        s.scaleX = zoom
        s.scaleY = zoom
        s.translationX = panX
        s.translationY = panY
    }

    private fun resetZoom() {
        zoom = 1f
        panX = 0f
        panY = 0f
        applyZoom()
    }

    private fun gestures() {
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager
        var startVolume = 0
        var startLight = 0.5f
        var mode = 0 // 0 rien, 1 glissement vertical, 2 avance horizontale
        var from = 0L
        var target = -1L
        var pinched = false
        var focusX = 0f
        var focusY = 0f
        val touch = findViewById<View>(R.id.touch)
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                startVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                val cur = window.attributes.screenBrightness
                startLight = if (cur >= 0) cur else 0.5f
                mode = 0
                from = player.currentPosition
                target = -1L
                return true
            }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (locked) {
                    unlock.visibility = if (unlock.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                } else showControls(controls.visibility != View.VISIBLE)
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!locked) jump((if (e.x < touch.width / 2f) -skip else skip) * 1000L)
                return true
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (locked || e1 == null || pinched || e2.pointerCount > 1) return false
                if (mode == 0) mode = if (abs(e2.x - e1.x) > abs(e2.y - e1.y)) 2 else 1
                if (mode == 2) {
                    val d = player.duration
                    if (d <= 0) return false
                    // toute la largeur de l'écran : deux minutes (ou la vidéo entière si plus courte)
                    val span = minOf(d, 120_000L)
                    target = (from + ((e2.x - e1.x) / touch.width.coerceAtLeast(1) * span).toLong()).coerceIn(0L, d)
                    val delta = target - from
                    flash(fmtTime(target) + "  (" + (if (delta < 0) "−" else "+") + fmtTime(abs(delta)) + ")")
                    return true
                }
                val part = (e1.y - e2.y) / touch.height.coerceAtLeast(1)
                if (e1.x < touch.width / 2f) {
                    val v = (startLight + part).coerceIn(0.02f, 1f)
                    val a = window.attributes
                    a.screenBrightness = v
                    window.attributes = a
                    flash("Luminosité " + (v * 100).toInt() + " %")
                } else {
                    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    val v = (startVolume + part * max).toInt().coerceIn(0, max)
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
                    flash("Volume " + (v * 100 / max) + " %")
                }
                return true
            }
        })
        val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
                if (locked) return false
                focusX = d.focusX
                focusY = d.focusY
                return true
            }
            override fun onScale(d: ScaleGestureDetector): Boolean {
                zoom = (zoom * d.scaleFactor).coerceIn(1f, 4f)
                panX += d.focusX - focusX
                panY += d.focusY - focusY
                focusX = d.focusX
                focusY = d.focusY
                applyZoom()
                flash("Zoom " + (zoom * 100).toInt() + " %")
                return true
            }
        })
        pinch.isQuickScaleEnabled = false
        touch.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) pinched = false
            pinch.onTouchEvent(e)
            if (e.pointerCount > 1 && !pinched) {
                pinched = true
                target = -1L
                val cancel = MotionEvent.obtain(e)
                cancel.action = MotionEvent.ACTION_CANCEL
                detector.onTouchEvent(cancel)
                cancel.recycle()
            }
            if (!pinched) detector.onTouchEvent(e)
            if (e.actionMasked == MotionEvent.ACTION_UP && target >= 0 && !pinched) {
                player.seekTo(target)
                target = -1L
            }
            true
        }
    }

    private fun flash(text: String) {
        hint.text = text
        hint.visibility = View.VISIBLE
        ui.removeCallbacks(hideHint)
        ui.postDelayed(hideHint, 900)
    }

    private fun showControls(on: Boolean) {
        controls.visibility = if (on && !locked) View.VISIBLE else View.GONE
        if (on) later() else immersive()
    }

    private fun later() {
        ui.removeCallbacks(hide)
        ui.postDelayed(hide, 4000)
    }

    private fun immersive() {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        c.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun speedDialog() {
        val v = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
        val names = arrayOf("0,5×", "0,75×", "1×", "1,25×", "1,5×", "2×")
        val cur = v.indexOfFirst { it == player.playbackParameters.speed }
        MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
            .setTitle("Vitesse de lecture")
            .setSingleChoiceItems(names, cur) { d, i ->
                player.setPlaybackSpeed(v[i])
                findViewById<TextView>(R.id.vSpeed).text = names[i]
                d.dismiss()
                immersive()
            }
            .show()
    }

    /** Sous-titres et pistes audio présents dans le fichier. */
    private fun tracksDialog() {
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        var n = 0
        player.currentTracks.groups.forEach { g ->
            if (g.type != C.TRACK_TYPE_TEXT && g.type != C.TRACK_TYPE_AUDIO) return@forEach
            val f = g.getTrackFormat(0)
            n++
            val kind = if (g.type == C.TRACK_TYPE_TEXT) "Sous-titres" else "Audio"
            val name = f.label ?: f.language?.let { java.util.Locale(it).getDisplayLanguage(java.util.Locale.FRENCH) } ?: "piste $n"
            labels.add("$kind : $name" + if (g.isSelected) "  ✓" else "")
            actions.add {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(g.type, false)
                    .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, 0))
                    .build()
            }
        }
        val playing = player.currentMediaItem?.mediaId ?: ""
        labels.add("Ajouter un fichier (.srt, .vtt, .ass)…")
        actions.add {
            subsKey = playing
            picking = true
            subsPicker.launch(arrayOf("*/*"))
        }
        labels.add("Sans sous-titres")
        actions.add {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        }
        MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
            .setTitle("Sous-titres et langue")
            .setItems(labels.toTypedArray()) { _, i -> actions[i](); immersive() }
            .show()
    }

    /** Continue à écouter la vidéo dans le lecteur de musique, écran éteint. */
    private fun audioOnly() {
        val item = player.currentMediaItem ?: return
        if (handingOver) return
        handingOver = true
        val pos = player.currentPosition
        player.pause()
        val app = applicationContext
        val f = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
        f.addListener({
            try {
                val c = f.get()
                c.setMediaItem(item, pos)
                c.prepare()
                c.play()
                Handler(Looper.getMainLooper()).postDelayed({ MediaController.releaseFuture(f) }, 3000)
                finish()
            } catch (e: Exception) {
                handingOver = false
                flash("Impossible de passer en audio seul")
            }
        }, ContextCompat.getMainExecutor(app))
    }

    private fun enterPip() {
        if (Build.VERSION.SDK_INT < 26) return
        try {
            val s = player.videoSize
            val b = PictureInPictureParams.Builder()
            if (s.width > 0 && s.height > 0) {
                val r = s.width.toFloat() / s.height
                if (r > 0.42f && r < 2.39f) b.setAspectRatio(Rational(s.width, s.height))
            }
            enterPictureInPictureMode(b.build())
        } catch (e: Exception) {
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (picking || !player.isPlaying) return
        when (onLeave) {
            0 -> if (!locked && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) enterPip()
            1 -> audioOnly()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) { controls.visibility = View.GONE; hint.visibility = View.GONE; resetZoom() }
    }

    override fun onStart() {
        super.onStart()
        ui.post(ticker)
    }

    override fun onStop() {
        ui.removeCallbacks(ticker)
        VideoLibrary.savePosition(this, currentId(), player.currentPosition, player.duration)
        // écran éteint ou autre application : le son continue si c'est le réglage choisi
        if (onLeave == 1 && player.isPlaying && !picking && !isFinishing) audioOnly()
        player.pause()
        super.onStop()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        player.release()
        super.onDestroy()
    }
}
