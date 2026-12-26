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

/** Lecteur vidéo : gestes, vitesse, sous-titres, format, image dans l'image, verrouillage. */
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

    private val hide = Runnable { if (player.isPlaying && !dragging) showControls(false) }
    private val hideHint = Runnable { hint.visibility = View.GONE }
    private val ticker = object : Runnable {
        override fun run() {
            val d = player.duration
            if (d > 0 && !dragging) {
                seek.progress = (player.currentPosition * 1000 / d).toInt()
                time.text = fmtTime(player.currentPosition) + " / " + fmtTime(d)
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

    private fun item(uri: Uri, id: String, title: String) = MediaItem.Builder()
        .setMediaId(id)
        .setUri(uri)
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist("Vidéo").build())
        .build()

    private fun click(id: Int, f: () -> Unit) = findViewById<View>(id).setOnClickListener { f(); later() }

    private fun buttons() {
        click(R.id.vBack) { finish() }
        click(R.id.vPlay) { if (player.isPlaying) player.pause() else player.play() }
        click(R.id.vBack10) { jump(-10_000) }
        click(R.id.vFwd10) { jump(10_000) }
        click(R.id.vPrev) { player.seekToPrevious() }
        click(R.id.vNext) { player.seekToNext() }
        click(R.id.vSpeed) { speedDialog() }
        click(R.id.vSubs) { tracksDialog() }
        click(R.id.vFormat) {
            format = (format + 1) % 3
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
        flash(if (ms > 0) "+10 s" else "−10 s")
    }

    private fun gestures() {
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager
        var startVolume = 0
        var startLight = 0.5f
        val touch = findViewById<View>(R.id.touch)
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                startVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                val cur = window.attributes.screenBrightness
                startLight = if (cur >= 0) cur else 0.5f
                return true
            }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (locked) {
                    unlock.visibility = if (unlock.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                } else showControls(controls.visibility != View.VISIBLE)
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!locked) jump(if (e.x < touch.width / 2f) -10_000 else 10_000)
                return true
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (locked || e1 == null || abs(e2.y - e1.y) < abs(e2.x - e1.x)) return false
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
        touch.setOnTouchListener { _, e -> detector.onTouchEvent(e) }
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
        val pos = player.currentPosition
        player.pause()
        val f = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        f.addListener({
            try {
                val c = f.get()
                c.setMediaItem(item, pos)
                c.prepare()
                c.play()
                ui.postDelayed({ MediaController.releaseFuture(f); finish() }, 600)
            } catch (e: Exception) {
                flash("Impossible de passer en audio seul")
            }
        }, ContextCompat.getMainExecutor(this))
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
        if (player.isPlaying && !locked && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) { controls.visibility = View.GONE; hint.visibility = View.GONE }
    }

    override fun onStart() {
        super.onStart()
        ui.post(ticker)
    }

    override fun onStop() {
        ui.removeCallbacks(ticker)
        VideoLibrary.savePosition(this, currentId(), player.currentPosition, player.duration)
        player.pause()
        super.onStop()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        player.release()
        super.onDestroy()
    }
}
