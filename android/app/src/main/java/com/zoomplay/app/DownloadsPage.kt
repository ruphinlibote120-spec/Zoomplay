package com.zoomplay.app

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Onglet Télécharger : coller un lien, suivre, ouvrir, relancer. */
class DownloadsPage(private val act: MainActivity, root: View) {
    private val link: EditText = root.findViewById(R.id.dLink)
    private val list: RecyclerView = root.findViewById(R.id.dList)
    private val empty: TextView = root.findViewById(R.id.dEmpty)
    private var jobs: List<Job> = emptyList()
    private val adapter = Adapter()
    private val refresh: () -> Unit = { render() }

    init {
        list.layoutManager = LinearLayoutManager(act)
        list.adapter = adapter
        list.itemAnimator = null
        root.findViewById<View>(R.id.dBrowser).setOnClickListener { BrowserActivity.open(act) }
        Sites.tiles(act, root.findViewById(R.id.dSites)) { BrowserActivity.open(act, it) }
        root.findViewById<View>(R.id.dPaste).setOnClickListener {
            var t = link.text.toString()
            if (Links.first(t) == null) {
                val cb = act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                t = cb.primaryClip?.getItemAt(0)?.coerceToText(act)?.toString() ?: ""
            }
            open(t)
        }
        link.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_GO) { open(link.text.toString()); true } else false
        }
    }

    private fun open(text: String) {
        val u = Links.first(text)
        if (u == null) {
            Toast.makeText(act, "Copiez d'abord le lien de la vidéo, puis appuyez sur Coller", Toast.LENGTH_LONG).show()
            return
        }
        link.setText("")
        act.startActivity(Intent(act, ShareActivity::class.java).putExtra(Intent.EXTRA_TEXT, u))
    }

    fun start() {
        Jobs.listen(refresh)
        render()
    }

    fun stop() = Jobs.unlisten(refresh)

    fun render() {
        jobs = Jobs.snapshot(act)
        empty.visibility = if (jobs.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun openDone(j: Job) {
        val u = Uri.parse(j.uri)
        try {
            when (j.kind) {
                Job.AUDIO -> { act.showPage(0); act.playDownloaded(u) }
                Job.VIDEO -> act.startActivity(Intent(act, VideoPlayerActivity::class.java).setData(u))
                else -> act.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, "image/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        } catch (e: Exception) {
            Toast.makeText(act, "Impossible d'ouvrir ce fichier", Toast.LENGTH_SHORT).show()
        }
    }

    private fun action(j: Job) {
        when (j.status) {
            Job.DONE -> openDone(j)
            Job.FAILED -> {
                Jobs.remove(act, j.id)
                // média repéré par le navigateur : on redonne sa page d'origine
                WebMedia.pending = if (j.referer.isEmpty()) null else WebMedia(j.url, WebMedia.kindOf(j.url)
                    ?: when (j.kind) { Job.AUDIO -> WebMedia.AUDIO; Job.PHOTO -> WebMedia.IMAGE; else -> WebMedia.VIDEO },
                    j.referer, j.ua, j.title)
                act.startActivity(Intent(act, ShareActivity::class.java).putExtra(Intent.EXTRA_TEXT, j.url))
            }
            else -> DownloadService.cancel(act, j.id)
        }
    }

    private fun forget(j: Job) {
        if (j.status == Job.RUNNING || j.status == Job.WAITING) return
        MaterialAlertDialogBuilder(act, R.style.ZoomDialog)
            .setTitle("Retirer de la liste ?")
            .setMessage("Le fichier téléchargé reste sur le téléphone.")
            .setPositiveButton("Retirer") { _, _ -> Jobs.remove(act, j.id) }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private class Holder(v: View, val icon: ImageView, val title: TextView, val sub: TextView,
                         val bar: ProgressBar, val button: ImageButton) : RecyclerView.ViewHolder(v)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = jobs.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val d = { x: Float -> act.dp(x).toInt() }
            val row = LinearLayout(act)
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(0, d(8f), 0, d(8f))
            row.layoutParams = RecyclerView.LayoutParams(-1, -2)
            val icon = ImageView(act)
            icon.setBackgroundResource(R.drawable.bg_box)
            icon.setPadding(d(12f), d(12f), d(12f), d(12f))
            row.addView(icon, LinearLayout.LayoutParams(d(52f), d(52f)))
            val col = LinearLayout(act)
            col.orientation = LinearLayout.VERTICAL
            val title = TextView(act)
            title.textSize = 14f
            title.maxLines = 2
            title.ellipsize = android.text.TextUtils.TruncateAt.END
            title.setTextColor(act.tc(R.attr.zText))
            col.addView(title)
            val sub = TextView(act)
            sub.textSize = 12f
            sub.setTextColor(act.tc(R.attr.zMuted))
            col.addView(sub)
            val bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal)
            bar.progressTintList = android.content.res.ColorStateList.valueOf(act.tc(R.attr.zAccent))
            col.addView(bar, LinearLayout.LayoutParams(-1, d(6f)).apply { topMargin = d(4f) })
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = d(12f) })
            val button = ImageButton(act)
            val tv = android.util.TypedValue()
            act.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
            button.setBackgroundResource(tv.resourceId)
            button.setColorFilter(act.tc(R.attr.zText))
            row.addView(button, LinearLayout.LayoutParams(d(48f), d(48f)))
            row.isClickable = true
            row.isFocusable = true
            return Holder(row, icon, title, sub, bar, button)
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val j = jobs[position]
            h.icon.setImageResource(when (j.kind) { Job.AUDIO -> R.drawable.ic_note; Job.PHOTO -> R.drawable.ic_image; else -> R.drawable.ic_video })
            h.icon.setColorFilter(act.tc(R.attr.zAccent))
            h.title.text = j.title
            val site = Links.platform(j.url)
            h.sub.text = when (j.status) {
                Job.WAITING -> "$site · En attente"
                Job.RUNNING -> "$site · " + j.progress + " %"
                Job.DONE -> site + " · " + when (j.kind) { Job.AUDIO -> "dans Musique"; Job.PHOTO -> "dans la galerie"; else -> "dans Vidéos" }
                else -> j.message.ifEmpty { "Échec" }
            }
            h.bar.visibility = if (j.status == Job.RUNNING) View.VISIBLE else View.GONE
            h.bar.progress = j.progress
            val (icon, label) = when (j.status) {
                Job.DONE -> R.drawable.ic_play to "Ouvrir"
                Job.FAILED -> R.drawable.ic_refresh to "Réessayer"
                else -> R.drawable.ic_close to "Annuler"
            }
            h.button.setImageResource(icon)
            h.button.contentDescription = label
            h.button.setOnClickListener { action(j) }
            h.itemView.setOnClickListener { if (j.status == Job.DONE) openDone(j) }
            h.itemView.setOnLongClickListener { forget(j); true }
        }
    }
}
