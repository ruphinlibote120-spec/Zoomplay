package com.zoomplay.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.concurrent.Executors

/** Onglet Vidéos : reprendre, parcourir par dossier, ouvrir, partager, supprimer. */
class VideosPage(private val act: AppCompatActivity, root: View, private val store: Store) {
    private val list: RecyclerView = root.findViewById(R.id.vList)
    private val empty: TextView = root.findViewById(R.id.vEmpty)
    private val search: EditText = root.findViewById(R.id.vSearch)
    private val tabs: LinearLayout = root.findViewById(R.id.vTabs)

    private var all: List<Video> = emptyList()
    private var shown: List<Video> = emptyList()
    private var tab = 0
    private var folder: String? = null
    private var asked = false
    private val thumbs = LruCache<Long, Bitmap>(80)
    private val pool = Executors.newFixedThreadPool(2)
    private var rows: List<Row> = emptyList()
    private val adapter = Adapter()

    private class Row(val kind: Int, val title: String = "", val video: Video? = null, val count: Int = 0, val progress: Int = 0)

    private val permission = act.registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    private val deleter = act.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) refresh()
    }

    init {
        listOf("Toutes", "Téléchargées", "Caméra", "Dossiers").forEachIndexed { i, n ->
            val tv = tabView(act, n)
            tv.setOnClickListener { tab = i; folder = null; render() }
            tabs.addView(tv)
        }
        val lm = GridLayoutManager(act, 2)
        lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = if (rows.getOrNull(position)?.kind == 2) 1 else 2
        }
        list.layoutManager = lm
        list.adapter = adapter
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { render() }
        })
        root.findViewById<View>(R.id.vSort).setOnClickListener { sortDialog() }
        empty.setOnClickListener { if (!granted()) permission.launch(perm()) }
    }

    private fun perm() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
    else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun granted() = ContextCompat.checkSelfPermission(act, perm()) == PackageManager.PERMISSION_GRANTED

    fun open() {
        if (!granted() && !asked) {
            asked = true
            permission.launch(perm())
        }
        refresh()
    }

    fun back(): Boolean {
        if (folder == null) return false
        folder = null
        render()
        return true
    }

    fun refresh() {
        Thread {
            val r = VideoLibrary.scan(act)
            act.runOnUiThread { if (!act.isDestroyed) { all = r; render() } }
        }.start()
    }

    private var sort: Int
        get() = store.prefs.getInt("videoSort", 0)
        set(v) { store.prefs.edit().putInt("videoSort", v).apply() }

    private fun sortDialog() {
        MaterialAlertDialogBuilder(act, R.style.ZoomDialog)
            .setTitle("Trier les vidéos")
            .setSingleChoiceItems(arrayOf("Récentes", "Nom (A-Z)", "Durée", "Taille"), sort) { d, i ->
                sort = i; d.dismiss(); render()
            }
            .show()
    }

    private fun sorted(l: List<Video>) = when (sort) {
        1 -> l.sortedBy { it.title.lowercase() }
        2 -> l.sortedByDescending { it.durationMs }
        3 -> l.sortedByDescending { it.size }
        else -> l.sortedByDescending { it.dateAdded }
    }

    private fun render() {
        for (i in 0 until tabs.childCount) styleTab(act, tabs.getChildAt(i) as TextView, i == tab)
        val q = search.text.toString().trim().lowercase()
        val out = ArrayList<Row>()
        var videos = when (tab) {
            1 -> all.filter { it.folder.contains("Zoomplay", true) || it.folder.contains("Download", true) }
            2 -> all.filter { it.folder.startsWith("DCIM", true) || it.folder.contains("Camera", true) }
            3 -> if (folder != null) all.filter { it.folder == folder } else emptyList()
            else -> all
        }
        if (q.isNotEmpty()) videos = videos.filter { it.title.lowercase().contains(q) }
        if (tab == 3 && folder == null) {
            all.groupBy { it.folder }.toSortedMap(String.CASE_INSENSITIVE_ORDER)
                .filter { q.isEmpty() || it.key.lowercase().contains(q) }
                .forEach { out.add(Row(3, it.key, null, it.value.size)) }
        } else {
            if (folder != null) out.add(Row(4, "← " + folder))
            if (tab == 0 && q.isEmpty()) {
                val pos = VideoLibrary.positions(act)
                val last = all.filter { pos.containsKey(it.id) }.maxByOrNull { pos[it.id]!![2] }
                if (last != null) {
                    val p = pos[last.id]!!
                    out.add(Row(0, "Reprendre"))
                    out.add(Row(1, "", last, 0, (p[0] * 1000 / p[1].coerceAtLeast(1)).toInt()))
                    out.add(Row(0, "Récentes"))
                }
            }
            shown = sorted(videos)
            shown.forEach { out.add(Row(2, "", it)) }
        }
        rows = out
        adapter.notifyDataSetChanged()
        empty.visibility = if (out.none { it.kind == 2 || it.kind == 3 }) View.VISIBLE else View.GONE
        empty.text = when {
            !granted() -> "Autorise l'accès aux vidéos pour les afficher.\nAppuie ici pour l'autoriser."
            q.isNotEmpty() -> "Aucun résultat."
            else -> "Aucune vidéo ici pour l'instant."
        }
    }

    private fun play(v: Video) {
        val l = if (shown.any { it.id == v.id }) shown else listOf(v)
        act.startActivity(
            Intent(act, VideoPlayerActivity::class.java)
                .putExtra("ids", l.map { it.id }.toLongArray())
                .putExtra("index", l.indexOfFirst { it.id == v.id }.coerceAtLeast(0))
        )
    }

    private fun menu(v: Video, anchor: View) {
        val m = PopupMenu(act, anchor)
        m.menu.add(0, 1, 0, "Lire")
        m.menu.add(0, 2, 1, "Partager")
        m.menu.add(0, 3, 2, "Supprimer")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> play(v)
                2 -> act.startActivity(Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("video/*").putExtra(Intent.EXTRA_STREAM, v.uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Partager la vidéo"))
                else -> delete(v)
            }
            true
        }
        m.show()
    }

    private fun delete(v: Video) {
        if (Build.VERSION.SDK_INT >= 30) {
            // Android affiche sa propre confirmation
            val pi = MediaStore.createDeleteRequest(act.contentResolver, listOf(v.uri))
            deleter.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            return
        }
        MaterialAlertDialogBuilder(act, R.style.ZoomDialog)
            .setTitle("Supprimer cette vidéo ?")
            .setMessage("« " + v.title + " » sera effacée définitivement du téléphone.")
            .setPositiveButton("Supprimer") { _, _ ->
                try {
                    act.contentResolver.delete(v.uri, null, null)
                    refresh()
                } catch (e: SecurityException) {
                    if (Build.VERSION.SDK_INT >= 29 && e is android.app.RecoverableSecurityException) {
                        deleter.launch(IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build())
                    } else {
                        Toast.makeText(act, "Suppression impossible", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun thumb(v: Video, img: ImageView) {
        img.tag = v.id
        val cached = thumbs.get(v.id)
        img.setImageBitmap(cached)
        if (cached != null) return
        pool.execute {
            val b = try {
                if (Build.VERSION.SDK_INT >= 29) act.contentResolver.loadThumbnail(v.uri, Size(480, 270), null)
                else @Suppress("DEPRECATION") MediaStore.Video.Thumbnails.getThumbnail(
                    act.contentResolver, v.id, MediaStore.Video.Thumbnails.MINI_KIND, null)
            } catch (e: Exception) {
                null
            }
            if (b != null) {
                thumbs.put(v.id, b)
                act.runOnUiThread { if (img.tag == v.id) img.setImageBitmap(b) }
            }
        }
    }

    private class Holder(
        v: View, val title: TextView, val sub: TextView? = null,
        val img: ImageView? = null, val badge: TextView? = null, val bar: ProgressBar? = null
    ) : RecyclerView.ViewHolder(v)

    /** Image 16:9 aux coins arrondis. */
    private class Wide(ctx: android.content.Context) : FrameLayout(ctx) {
        override fun onMeasure(w: Int, h: Int) {
            val width = MeasureSpec.getSize(w)
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(width * 9 / 16, MeasureSpec.EXACTLY))
        }
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = rows[position].kind

        private fun text(size: Float, color: Int, bold: Boolean = false): TextView {
            val t = TextView(act)
            t.textSize = size
            t.setTextColor(act.tc(color))
            if (bold) t.setTypeface(null, android.graphics.Typeface.BOLD)
            t.maxLines = 1
            t.ellipsize = android.text.TextUtils.TruncateAt.END
            return t
        }

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): Holder {
            val d = { x: Float -> act.dp(x).toInt() }
            val box = LinearLayout(act)
            box.orientation = LinearLayout.VERTICAL
            box.layoutParams = RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT)
            box.setPadding(d(6f), d(6f), d(6f), d(6f))
            if (type == 0 || type == 3 || type == 4) {
                val t = text(if (type == 3) 15f else 16f, R.attr.zText, true)
                box.addView(t)
                var sub: TextView? = null
                if (type == 3) {
                    box.setBackgroundResource(R.drawable.bg_box)
                    (box.layoutParams as RecyclerView.LayoutParams).setMargins(d(6f), d(4f), d(6f), d(4f))
                    box.setPadding(d(14f), d(12f), d(14f), d(12f))
                    sub = text(12f, R.attr.zMuted)
                    box.addView(sub)
                } else if (type == 4) {
                    box.minimumHeight = d(48f)
                    box.gravity = Gravity.CENTER_VERTICAL
                }
                return Holder(box, t, sub)
            }
            val frame = Wide(act)
            frame.setBackgroundColor(act.tc(R.attr.zSurface2))
            roundCorners(frame, act.dp(12f))
            val img = ImageView(act)
            img.scaleType = ImageView.ScaleType.CENTER_CROP
            frame.addView(img, FrameLayout.LayoutParams(-1, -1))
            val badge = text(12f, R.attr.zText, true)
            badge.setTextColor(-1)
            badge.setBackgroundColor(0xBF000000.toInt())
            badge.setPadding(d(6f), d(1f), d(6f), d(1f))
            val blp = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END)
            blp.setMargins(0, 0, d(8f), d(8f))
            frame.addView(badge, blp)
            box.addView(frame, LinearLayout.LayoutParams(-1, -2))
            var bar: ProgressBar? = null
            if (type == 1) {
                bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal)
                bar.max = 1000
                bar.progressTintList = android.content.res.ColorStateList.valueOf(act.tc(R.attr.zAccent))
                box.addView(bar, LinearLayout.LayoutParams(-1, d(4f)).apply { topMargin = d(6f) })
            }
            val t = text(14f, R.attr.zText, true)
            box.addView(t, LinearLayout.LayoutParams(-1, -2).apply { topMargin = d(6f) })
            val sub = text(12f, R.attr.zMuted)
            box.addView(sub)
            box.isClickable = true
            box.isFocusable = true
            return Holder(box, t, sub, img, badge, bar)
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val r = rows[position]
            when (r.kind) {
                0 -> h.title.text = r.title
                3 -> {
                    h.title.text = r.title
                    h.sub?.text = r.count.toString() + " vidéo(s)"
                    h.itemView.setOnClickListener { folder = r.title; render() }
                }
                4 -> {
                    h.title.text = r.title
                    h.itemView.setOnClickListener { back() }
                }
                else -> {
                    val v = r.video!!
                    h.title.text = v.title
                    h.sub?.text = v.folder.substringAfterLast('/') + " · " + android.text.format.Formatter.formatShortFileSize(act, v.size)
                    h.badge?.text = fmtTime(v.durationMs)
                    h.bar?.progress = r.progress
                    thumb(v, h.img!!)
                    h.itemView.setOnClickListener { play(v) }
                    h.itemView.setOnLongClickListener { menu(v, it); true }
                }
            }
        }
    }
}
