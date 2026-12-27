package com.zoomplay.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Fondu enchaîné : un second lecteur termine le titre qui sort (volume qui baisse)
 * pendant que le lecteur principal commence déjà le suivant (volume qui monte).
 */
class Crossfader(private val ctx: Context, private val player: ExoPlayer, private val store: Store) {
    private val handler = Handler(Looper.getMainLooper())
    private var tail: ExoPlayer? = null
    private var tailFor = ""
    private var fadingSince = 0L
    private var fadeMs = 0L
    private var switching = false

    private val tick = object : Runnable {
        override fun run() {
            step()
            handler.postDelayed(this, 100)
        }
    }

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                handler.removeCallbacks(tick)
                if (isPlaying) handler.post(tick)
            }
            // appel entrant ou autre application qui prend le son : le titre sortant s'arrête aussi
            override fun onPlaybackSuppressionReasonChanged(reason: Int) {
                if (reason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) stop()
            }
            // pause, saut ou changement de titre demandé par l'utilisateur : le fondu s'arrête net
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) stop()
            }
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                // (les ajustements internes du lecteur après un saut ne comptent pas)
                if (!switching && (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_REMOVE)) {
                    if (fadingSince > 0) Log.i("Zoomplay", "fondu interrompu (saut $reason)")
                    stop()
                }
            }
        })
    }

    private fun step() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (fadingSince > 0) {
            val p = ((now - fadingSince).toFloat() / fadeMs).coerceIn(0f, 1f)
            tail?.volume = cos(p * Math.PI / 2).toFloat()
            player.volume = sin(p * Math.PI / 2).toFloat()
            if (p >= 1f) {
                Log.i("Zoomplay", "fondu : terminé, titre sortant à ${tail?.currentPosition} ms")
                stop()
            }
            return
        }
        val ms = store.fadeSec * 1000L
        val id = player.currentMediaItem?.mediaId ?: return
        val dur = player.duration
        if (ms <= 0 || !player.isPlaying || player.repeatMode == Player.REPEAT_MODE_ONE ||
            !player.hasNextMediaItem() || player.pauseAtEndOfMediaItems || dur == C.TIME_UNSET || dur < ms * 3
        ) {
            if (tail != null) stop()
            return
        }
        val speed = player.playbackParameters.speed
        val left = ((dur - player.currentPosition) / speed).toLong()
        if (left > ms + 2000) {
            if (tail != null) stop()
            return
        }
        if (tail == null || tailFor != id) prepare(id, (dur - (ms * speed).toLong()).coerceAtLeast(0))
        val t = tail ?: return
        if (left <= ms && t.playbackState == Player.STATE_READY) {
            val pos = player.currentPosition
            if (abs(t.currentPosition - pos) > 250) t.seekTo(pos)
            t.playbackParameters = player.playbackParameters
            t.volume = 1f
            t.play()
            Log.i("Zoomplay", "fondu : début ($left ms)")
            fadeMs = left.coerceAtLeast(500)
            fadingSince = now
            player.volume = 0f
            switching = true
            player.seekToNextMediaItem()
            switching = false
        }
    }

    private fun prepare(id: String, at: Long) {
        stop()
        val item = player.currentMediaItem ?: return
        val t = ExoPlayer.Builder(ctx)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), false)
            .build()
        // même session audio : l'égaliseur et l'amplificateur s'appliquent aussi au titre qui sort
        if (player.audioSessionId != C.AUDIO_SESSION_ID_UNSET) t.audioSessionId = player.audioSessionId
        t.setMediaItem(item, at)
        t.prepare()
        tail = t
        tailFor = id
    }

    fun stop() {
        fadingSince = 0L
        tail?.release()
        tail = null
        tailFor = ""
        player.volume = 1f
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        tail?.release()
        tail = null
    }

    companion object {
        private val CHOICES = intArrayOf(0, 2, 4, 6, 10)

        fun label(sec: Int) = if (sec <= 0) "Désactivé" else "$sec secondes"

        fun dialog(ctx: Context, store: Store, after: () -> Unit = {}) {
            MaterialAlertDialogBuilder(ctx, R.style.ZoomDialog)
                .setTitle("Fondu entre les chansons")
                .setSingleChoiceItems(CHOICES.map { label(it) }.toTypedArray(), CHOICES.indexOf(store.fadeSec)) { d, i ->
                    store.fadeSec = CHOICES[i]
                    d.dismiss()
                    after()
                }
                .show()
        }
    }
}
