package com.zoomplay.app

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** File d'attente : toucher pour lire, glisser la poignée pour déplacer, ✕ pour retirer. */
object QueueDialog {
    private class Row(val box: LinearLayout, val handle: ImageView, val text: TextView, val remove: ImageButton) :
        RecyclerView.ViewHolder(box)

    @SuppressLint("ClickableViewAccessibility", "NotifyDataSetChanged")
    fun show(act: AppCompatActivity, c: MediaController) {
        if (c.mediaItemCount == 0) return
        val list = RecyclerView(act)
        list.layoutManager = LinearLayoutManager(act)
        list.itemAnimator = null
        lateinit var touch: ItemTouchHelper
        fun d(v: Float) = act.dp(v).toInt()

        val adapter = object : RecyclerView.Adapter<Row>() {
            override fun getItemCount() = c.mediaItemCount

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Row {
                val box = LinearLayout(act)
                box.layoutParams = RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, d(56f))
                box.gravity = Gravity.CENTER_VERTICAL
                box.setPadding(d(8f), 0, d(4f), 0)
                val handle = ImageView(act)
                handle.setImageResource(R.drawable.ic_drag)
                handle.setColorFilter(act.tc(R.attr.zMuted))
                handle.contentDescription = "Déplacer"
                handle.setPadding(d(10f), d(12f), d(10f), d(12f))
                box.addView(handle, LinearLayout.LayoutParams(d(44f), d(48f)))
                val text = TextView(act)
                text.textSize = 14f
                text.maxLines = 2
                text.ellipsize = android.text.TextUtils.TruncateAt.END
                box.addView(text, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                val remove = ImageButton(act)
                remove.setImageResource(R.drawable.ic_close)
                remove.setColorFilter(act.tc(R.attr.zMuted))
                remove.background = null
                remove.contentDescription = "Retirer de la file"
                box.addView(remove, LinearLayout.LayoutParams(d(48f), d(48f)))
                val h = Row(box, handle, text, remove)
                handle.setOnTouchListener { _, e ->
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) touch.startDrag(h)
                    false
                }
                box.setOnClickListener {
                    val i = h.bindingAdapterPosition
                    if (i >= 0) { c.seekToDefaultPosition(i); c.play() }
                }
                remove.setOnClickListener {
                    val i = h.bindingAdapterPosition
                    if (i >= 0) { c.removeMediaItem(i); notifyDataSetChanged() }
                }
                return h
            }

            override fun onBindViewHolder(h: Row, i: Int) {
                val md = c.getMediaItemAt(i).mediaMetadata
                val now = i == c.currentMediaItemIndex
                h.text.text = (if (now) "▶ " else "") + (md.title ?: "Titre") + (md.artist?.let { "\n$it" } ?: "")
                h.text.setTextColor(act.tc(if (now) R.attr.zAccent else R.attr.zText))
            }
        }

        touch = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun onMove(r: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
                val a = from.bindingAdapterPosition
                val b = to.bindingAdapterPosition
                c.moveMediaItem(a, b)
                adapter.notifyItemMoved(a, b)
                return true
            }
            override fun onSwiped(h: RecyclerView.ViewHolder, direction: Int) {}
            override fun clearView(r: RecyclerView, h: RecyclerView.ViewHolder) {
                super.clearView(r, h)
                adapter.notifyDataSetChanged()
            }
        })
        list.adapter = adapter
        touch.attachToRecyclerView(list)
        list.scrollToPosition(c.currentMediaItemIndex)

        val listener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                adapter.notifyDataSetChanged()
            }
        }
        c.addListener(listener)
        val dialog = MaterialAlertDialogBuilder(act, R.style.ZoomDialog)
            .setTitle(if (c.shuffleModeEnabled) "File d'attente (lecture aléatoire)" else "File d'attente")
            .setView(list)
            .setPositiveButton("Fermer", null)
            .show()
        dialog.setOnDismissListener { c.removeListener(listener) }
    }
}
