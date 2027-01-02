package com.zoomplay.app

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.app.RecoverableSecurityException
import android.content.Context
import android.content.IntentSender
import androidx.activity.result.IntentSenderRequest
import android.widget.CheckBox
import android.content.ContentValues
import android.media.MediaScannerConnection
import java.io.File
import android.widget.ScrollView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.common.util.concurrent.ListenableFuture

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PAGE = "page"
        const val EXTRA_FROM_BROWSER = "fromBrowser"

        /** À augmenter avec chaque version qui apporte des nouveautés à montrer. */
        private const val NEWS = 1
        private const val NEWS_TEXT = "• Un navigateur dans Zoomplay : onglet Télécharger, « Naviguer et télécharger ».\n\n" +
            "• Raccourcis YouTube, Facebook, TikTok, Instagram, Snapchat et autres.\n\n" +
            "• Le bouton en bas à droite s’allume quand une vidéo ou un son est repéré : choix de la qualité ou audio seul.\n\n" +
            "• Les téléchargements se lisent dans Zoomplay : Vidéos et Musique.\n\n" +
            "Les contenus protégés ne se téléchargent pas. YouTube interdit le téléchargement dans ses conditions et peut le bloquer à tout moment."
    }

    /** Vient du navigateur : « retour » y ramène. */
    private var fromBrowser = false

    private fun showNews() {
        if (store.prefs.getInt("news", 0) >= NEWS) return
        MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
            .setTitle("Nouveautés de Zoomplay")
            .setMessage(NEWS_TEXT)
            .setPositiveButton("Compris", null)
            .setOnDismissListener { store.prefs.edit().putInt("news", NEWS).apply() }
            .show()
    }

    private lateinit var store: Store
    private val ui = Handler(Looper.getMainLooper())

    private var all: List<Track> = emptyList()
    private var shown: List<Track> = emptyList()
    private var tab = 0
    private var group: Entry? = null

    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var search: EditText
    private lateinit var chips: LinearLayout
    private lateinit var btnPlay: View
    private lateinit var btnShuffle: View
    private lateinit var btnSort: TextView
    private lateinit var btnExtra: MaterialButton
    private lateinit var count: TextView
    private lateinit var btnMic: View

    private var page = 0
    private val navItems = ArrayList<Pair<ImageView, TextView>>()
    private lateinit var videos: VideosPage
    private lateinit var downloads: DownloadsPage
    private lateinit var mini: View
    private lateinit var miniCover: ImageView
    private lateinit var miniTitle: TextView
    private lateinit var miniArtist: TextView
    private lateinit var miniPlay: ImageButton
    private lateinit var miniProgress: ProgressBar

    private lateinit var trackAdapter: TrackAdapter
    private lateinit var entryAdapter: EntryAdapter
    private val chipNames = listOf("Titres", "Playlists", "Favoris", "Artistes", "Albums", "Stats", "Dossiers")
    /** Onglets visibles : Favoris et statistiques sont rangés dans Playlists. */
    private val visibleTabs = intArrayOf(0, 1, 3, 4, 6)

    private var audioGranted = false

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        audioGranted = hasAudioPermission()
        if (audioGranted) scan() else refresh()
    }

    private val micLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startVoice() else {
            store.micOn = false
            updateMicUi()
            Toast.makeText(this, "Le micro est nécessaire pour les commandes vocales", Toast.LENGTH_LONG).show()
        }
    }

    private var pendingDelete: List<Track> = emptyList()

    private val deleteLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == RESULT_OK) {
            if (Build.VERSION.SDK_INT >= 30) {
                toast("Doublons supprimés")
                scan()
            } else {
                deleteTracks(pendingDelete)
            }
        }
    }

    private var pendingRename: List<Fix> = emptyList()

    private var pendingCoverUri: Uri? = null
    private var removeCover = false
    private var coverStatus: TextView? = null

    private val backupLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { u ->
        if (u != null) doBackup(u)
    }

    private val restoreLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) confirmRestore(u)
    }

    private val coverLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { u ->
        if (u != null) {
            pendingCoverUri = u
            removeCover = false
            coverStatus?.text = "Nouvelle pochette choisie ✓"
        }
    }

    private val writeLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == RESULT_OK) runRename(pendingRename) else toast("Autorisation refusée : rien n'a été renommé")
    }

    private val rescan = Runnable { scan() }

    private val observer = object : ContentObserver(ui) {
        override fun onChange(selfChange: Boolean) {
            ui.removeCallbacks(rescan)
            ui.postDelayed(rescan, 1500)
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            val c = controller
            if (c != null && c.duration > 0) {
                miniProgress.progress = (c.currentPosition * 1000 / c.duration).toInt().coerceIn(0, 1000)
            }
            ui.postDelayed(this, 500)
        }
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            updateMini()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        store = Store(this)
        setTheme(Themes.current(store).styleRes)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        list = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        search = findViewById(R.id.search)
        chips = findViewById(R.id.chips)
        btnPlay = findViewById(R.id.btnPlay)
        btnShuffle = findViewById(R.id.btnShuffle)
        btnSort = findViewById(R.id.btnSort)
        btnExtra = findViewById(R.id.btnExtra)
        count = findViewById(R.id.count)
        btnMic = findViewById(R.id.btnMic)
        mini = findViewById(R.id.mini)
        miniCover = findViewById(R.id.miniCover)
        miniTitle = findViewById(R.id.miniTitle)
        miniArtist = findViewById(R.id.miniArtist)
        miniPlay = findViewById(R.id.miniPlay)
        miniProgress = findViewById(R.id.miniProgress)
        roundCorners(miniCover, dp(8f))

        trackAdapter = TrackAdapter(
            store,
            onClick = { pos -> play(shown, pos, null) },
            onMore = { t, v -> trackMenu(t, v) }
        )
        entryAdapter = EntryAdapter(
            onClick = { e -> group = e; refresh() },
            onLong = { e -> e.pl?.let { playlistMenu(it) } }
        )
        list.layoutManager = LinearLayoutManager(this)

        visibleTabs.forEach { i ->
            val tv = tabView(this, chipNames[i])
            tv.tag = i
            tv.setOnClickListener { tab = i; group = null; refresh() }
            chips.addView(tv)
        }

        btnSort.setOnClickListener { sortDialog() }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { refresh() }
        })

        btnPlay.setOnClickListener { if (shown.isNotEmpty()) play(shown, 0, null) }
        btnShuffle.setOnClickListener {
            if (shown.isNotEmpty()) play(shown, shown.indices.random(), true)
        }
        btnExtra.setOnClickListener {
            if (group != null) { group = null; refresh() } else askNewPlaylist(null)
        }
        btnMic.setOnClickListener { toggleMic() }
        empty.setOnClickListener { if (!hasAudioPermission()) requestPerms() }

        miniPlay.setOnClickListener {
            val c = controller ?: return@setOnClickListener
            if (c.mediaItemCount == 0) {
                if (all.isNotEmpty()) play(all, 0, null)
            } else if (c.isPlaying) c.pause() else c.play()
        }
        findViewById<View>(R.id.miniNext).setOnClickListener { controller?.seekToNext() }
        mini.setOnClickListener { startActivity(Intent(this, PlayerActivity::class.java)) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (page == 2 && fromBrowser) { fromBrowser = false; BrowserActivity.open(this@MainActivity); return }
                if (page == 1 && videos.back()) return
                if (page != 0) showPage(0)
                else if (group != null) { group = null; refresh() }
                else { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true }
            }
        })

        videos = VideosPage(this, findViewById(R.id.pageVideos), store)
        downloads = DownloadsPage(this, findViewById(R.id.pageDownloads))
        buildNav()

        audioGranted = hasAudioPermission()
        if (audioGranted) scan() else requestPerms()
        refresh()
        updateMicUi()
        showPage(savedInstanceState?.getInt("page") ?: intent.getIntExtra(EXTRA_PAGE, 0))
        if (savedInstanceState == null) handleViewIntent(intent)
        // pas par-dessus un fichier ouvert depuis une autre application
        if (savedInstanceState == null && intent?.action != Intent.ACTION_VIEW) showNews()
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val f = MediaController.Builder(this, token).buildAsync()
        future = f
        f.addListener({
            try {
                val c = f.get()
                controller = c
                c.addListener(listener)
                updateMini()
                pendingOpen?.let { pendingOpen = null; openUri(it) }
            } catch (e: Exception) {
            }
        }, ContextCompat.getMainExecutor(this))
        try {
            contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, observer)
        } catch (e: Exception) {
        }
        ui.post(ticker)
        downloads.start()
        Updater.listener = { renderUpdate() }
        renderUpdate()
        Updater.check(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("page", page)
    }

    override fun onResume() {
        super.onResume()
        if (hasAudioPermission()) {
            audioGranted = true
            scan()
        }
        if (store.micOn && hasMicPermission()) startVoice() else updateMicUi()
        if (page == 1) videos.refresh()
        if (page == 3) buildSettings()
        // retour de la page Android « autoriser cette source »
        if (askedInstallRight) {
            askedInstallRight = false
            if (packageManager.canRequestPackageInstalls()) startUpdate()
        }
    }

    override fun onStop() {
        Updater.listener = null
        downloads.stop()
        ui.removeCallbacks(ticker)
        ui.removeCallbacks(rescan)
        try { contentResolver.unregisterContentObserver(observer) } catch (e: Exception) {}
        controller?.removeListener(listener)
        future?.let { MediaController.releaseFuture(it) }
        future = null
        controller = null
        super.onStop()
    }

    // ---- Mise à jour de Zoomplay ----

    private var askedInstallRight = false

    private fun renderUpdate() {
        val bar = findViewById<View>(R.id.updateBar)
        val r = Updater.release
        if (r == null || Updater.state == Updater.State.NONE) {
            bar.visibility = View.GONE
            return
        }
        bar.visibility = View.VISIBLE
        val text = findViewById<TextView>(R.id.updateText)
        val button = findViewById<TextView>(R.id.updateButton)
        button.visibility = View.VISIBLE
        when (Updater.state) {
            Updater.State.DOWNLOADING -> {
                text.text = "Téléchargement de la version 1.${r.code}… ${Updater.percent} %"
                button.visibility = View.GONE
            }
            Updater.State.READY -> {
                text.text = "Version 1.${r.code} prête"
                button.text = "Installer"
            }
            Updater.State.FAILED -> {
                text.text = "Le téléchargement a échoué"
                button.text = "Réessayer"
            }
            else -> {
                text.text = "Nouvelle version 1.${r.code} (${r.size / 1_000_000} Mo)"
                button.text = "Mettre à jour"
            }
        }
        button.setOnClickListener { startUpdate() }
        if (Updater.state == Updater.State.READY && Updater.wantInstall) installUpdate()
    }

    private fun startUpdate() {
        if (!packageManager.canRequestPackageInstalls()) {
            MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
                .setTitle("Autoriser la mise à jour")
                .setMessage("Android demande une autorisation, une seule fois : activez « Autoriser cette source » pour Zoomplay, puis revenez ici.")
                .setPositiveButton("Continuer") { _, _ ->
                    askedInstallRight = true
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                }
                .setNegativeButton("Plus tard", null)
                .show()
            return
        }
        if (Updater.state == Updater.State.READY) installUpdate()
        else {
            Updater.wantInstall = true
            Updater.download(this)
        }
    }

    private fun installUpdate() {
        Updater.wantInstall = false
        val i = Updater.installIntent(this) ?: return
        try {
            startActivity(i)
        } catch (e: Exception) {
            toast("Impossible d’ouvrir l’installation")
        }
    }

    // ---- Pages ----

    private fun buildNav() {
        val nav = findViewById<LinearLayout>(R.id.nav)
        val icons = intArrayOf(R.drawable.ic_note, R.drawable.ic_video, R.drawable.ic_download, R.drawable.ic_settings)
        val names = listOf("Musique", "Vidéos", "Télécharger", "Réglages")
        names.forEachIndexed { i, n ->
            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            col.gravity = android.view.Gravity.CENTER
            col.setPadding(0, dp(7f).toInt(), 0, dp(8f).toInt())
            col.isClickable = true
            col.isFocusable = true
            col.contentDescription = n
            val img = ImageView(this)
            img.setImageResource(icons[i])
            img.setPadding(dp(16f).toInt(), dp(4f).toInt(), dp(16f).toInt(), dp(4f).toInt())
            col.addView(img, LinearLayout.LayoutParams(dp(56f).toInt(), dp(30f).toInt()))
            val tv = TextView(this)
            tv.text = n
            tv.textSize = 12f
            tv.maxLines = 1
            tv.gravity = android.view.Gravity.CENTER
            col.addView(tv)
            col.setOnClickListener { showPage(i) }
            nav.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            navItems.add(img to tv)
        }
    }

    fun showPage(p: Int) {
        page = p.coerceIn(0, 3)
        val ids = intArrayOf(R.id.pageMusic, R.id.pageVideos, R.id.pageDownloads, R.id.pageSettings)
        ids.forEachIndexed { i, id -> findViewById<View>(id).visibility = if (i == page) View.VISIBLE else View.GONE }
        navItems.forEachIndexed { i, (img, tv) ->
            val on = i == page
            img.setColorFilter(tc(if (on) R.attr.zAccent else R.attr.zMuted))
            tv.setTextColor(tc(if (on) R.attr.zText else R.attr.zMuted))
            tv.setTypeface(null, if (on) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            img.background = if (on) android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(15f)
                setColor(tc(R.attr.zSurface2))
            } else null
        }
        currentFocus?.let {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(it.windowToken, 0)
        }
        if (page == 1) videos.open()
        if (page == 2) downloads.render()
        if (page == 3) buildSettings()
        updateMini()
    }

    /** Lit un fichier téléchargé (audio) dans le lecteur de musique. */
    fun playDownloaded(u: Uri) {
        openUri(u)
    }

    // ---- Permissions ----

    private fun hasAudioPermission(): Boolean {
        val p = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE
        return ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasMicPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun requestPerms() {
        val req = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            req.add(Manifest.permission.READ_MEDIA_AUDIO)
            req.add(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            req.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            if (Build.VERSION.SDK_INT <= 28) req.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        permLauncher.launch(req.toTypedArray())
    }

    // ---- Library ----

    private fun scan() {
        if (!hasAudioPermission()) return
        Thread {
            val r = try { Library.scan(this) } catch (e: Exception) { emptyList() }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                all = r
                refresh()
                updateMini()
            }
        }.start()
    }

    private fun byIds(ids: List<Long>): List<Track> {
        val m = all.associateBy { it.id }
        return ids.mapNotNull { m[it] }
    }

    private fun sorted(l: List<Track>): List<Track> = when (store.sortMode) {
        1 -> l.sortedBy { it.title.lowercase() }
        2 -> l.sortedBy { it.artist.lowercase() }
        3 -> l.sortedByDescending { it.durationMs }
        else -> l.sortedByDescending { it.dateAdded }
    }

    private fun smartEntries(): List<Entry> {
        val f = store.favorites()
        val favs = sorted(all.filter { f.contains(it.id) })
        return listOf(Entry("Favoris", favs.size, null, favs, true)) + statsEntries()
    }

    private fun statsEntries(): List<Entry> {
        val st = store.stats()
        val most = all.filter { (st[it.id]?.get(0) ?: 0L) > 0L }
            .sortedByDescending { st[it.id]?.get(0) ?: 0L }.take(50)
        val recent = all.filter { (st[it.id]?.get(1) ?: 0L) > 0L }
            .sortedByDescending { st[it.id]?.get(1) ?: 0L }.take(50)
        val since = System.currentTimeMillis() / 1000 - 7 * 86400
        val week = all.filter { it.dateAdded >= since }.sortedByDescending { it.dateAdded }
        return listOf(
            Entry("Les plus écoutées", most.size, null, most, true),
            Entry("Écoutées récemment", recent.size, null, recent, true),
            Entry("Ajoutées cette semaine", week.size, null, week, true)
        )
    }

    private fun entries(): List<Entry> = when (tab) {
        5 -> statsEntries()
        6 -> all.groupBy { it.folder }.toSortedMap(String.CASE_INSENSITIVE_ORDER)
            .map { Entry(it.key, it.value.size, null, it.value) }
        1 -> smartEntries() + store.playlists().map { Entry(it.name, it.ids.size, it, byIds(it.ids)) }
        3 -> all.groupBy { it.artist }.toSortedMap(String.CASE_INSENSITIVE_ORDER)
            .map { Entry(it.key, it.value.size, null, it.value) }
        else -> all.groupBy { it.album.ifBlank { "Album inconnu" } }.toSortedMap(String.CASE_INSENSITIVE_ORDER)
            .map { Entry(it.key, it.value.size, null, it.value) }
    }

    private fun refresh() {
        val q = search.text.toString().trim().lowercase()
        var g = group
        val gp = g?.pl
        if (gp != null) {
            val pid = gp.id
            g = store.playlists().firstOrNull { it.id == pid }?.let { Entry(it.name, it.ids.size, it, byIds(it.ids)) }
            group = g
        }
        if (g != null && g.keepOrder) {
            val gn = g.name
            g = smartEntries().firstOrNull { it.name == gn }
            group = g
        }
        val showEntries = g == null && (tab == 1 || tab == 3 || tab == 4 || tab == 5 || tab == 6)

        chips.forEachIndexedChild { _, tv ->
            styleTab(this, tv, tv.tag == tab)
        }
        btnSort.text = listOf("Récents", "Titre", "Artiste", "Durée")[store.sortMode.coerceIn(0, 3)] + " ▾"

        btnPlay.visibility = if (showEntries) View.GONE else View.VISIBLE
        btnShuffle.visibility = if (showEntries) View.GONE else View.VISIBLE
        btnSort.visibility = if (showEntries || g?.keepOrder == true) View.GONE else View.VISIBLE
        btnExtra.visibility = if (g != null || tab == 1) View.VISIBLE else View.GONE
        btnExtra.text = if (g != null) "← Retour" else "Nouvelle playlist"

        if (showEntries) {
            var es = entries()
            if (q.isNotEmpty()) es = es.filter { it.name.lowercase().contains(q) }
            entryAdapter.submit(es)
            if (list.layoutManager !is LinearLayoutManager || list.layoutManager is GridLayoutManager) list.layoutManager = LinearLayoutManager(this)
            if (list.adapter !== entryAdapter) list.adapter = entryAdapter
            shown = emptyList()
            count.text = es.size.toString() + " " + (if (tab == 1) "liste(s)" else chipNames[tab].lowercase().trimEnd('s') + "(s)")
            showEmpty(
                es.isEmpty(),
                if (!hasAudioPermission()) "Autorise l'accès à la musique pour afficher tes titres.\nAppuie ici pour l'autoriser."
                else "Aucun résultat."
            )
        } else {
            var l: List<Track> = when {
                g != null -> if (g.pl != null || g.keepOrder) g.tracks else sorted(g.tracks)
                else -> sorted(all)
            }
            if (q.isNotEmpty()) {
                l = l.filter {
                    it.title.lowercase().contains(q) || it.artist.lowercase().contains(q) ||
                        it.album.lowercase().contains(q)
                }
            }
            shown = l
            val wantGrid = store.listStyle == 3
            val isGrid = list.layoutManager is GridLayoutManager
            if (wantGrid != isGrid) list.layoutManager = if (wantGrid) GridLayoutManager(this, 2) else LinearLayoutManager(this)
            trackAdapter.submit(l)
            if (list.adapter !== trackAdapter) list.adapter = trackAdapter
            count.text = if (g != null) g.name + " · " + l.size else l.size.toString() + " titre(s)"
            showEmpty(
                l.isEmpty(),
                when {
                    !hasAudioPermission() -> "Autorise l'accès à la musique pour afficher tes titres.\nAppuie ici pour l'autoriser."
                    g?.name == "Favoris" && g.pl == null -> "Aucun favori pour l'instant.\nAppuie sur ⋮ à côté d'un titre pour l'ajouter."
                    q.isNotEmpty() -> "Aucun résultat."
                    g != null && g.keepOrder -> "Écoute quelques chansons : cette liste se remplit toute seule."
                    g != null -> "Cette liste est vide."
                    else -> "Aucun fichier audio trouvé sur le téléphone."
                }
            )
        }
        updateMini()
    }

    private inline fun LinearLayout.forEachIndexedChild(f: (Int, TextView) -> Unit) {
        for (i in 0 until childCount) f(i, getChildAt(i) as TextView)
    }

    private fun toggleSearch() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (search.visibility == View.GONE) {
            search.visibility = View.VISIBLE
            search.requestFocus()
            imm.showSoftInput(search, InputMethodManager.SHOW_IMPLICIT)
        } else {
            search.setText("")
            search.visibility = View.GONE
            imm.hideSoftInputFromWindow(search.windowToken, 0)
        }
    }

    private fun sortDialog() {
        val labels = arrayOf("Récemment ajoutés", "Titre (A-Z)", "Artiste (A-Z)", "Durée (la plus longue)")
        MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
            .setTitle("Trier les titres")
            .setSingleChoiceItems(labels, store.sortMode) { d, i ->
                store.sortMode = i
                d.dismiss()
                refresh()
            }
            .show()
    }

    private fun showEmpty(on: Boolean, msg: String) {
        empty.text = msg
        empty.visibility = if (on) View.VISIBLE else View.GONE
    }

    // ---- Lecture ----

    private fun play(tracks: List<Track>, index: Int, shuffle: Boolean?) {
        val c = controller ?: run {
            Toast.makeText(this, "Le lecteur démarre, réessaie dans un instant", Toast.LENGTH_SHORT).show()
            return
        }
        if (tracks.isEmpty()) return
        if (shuffle != null) c.shuffleModeEnabled = shuffle
        c.setMediaItems(tracks.map { it.toMediaItem() }, index.coerceIn(0, tracks.size - 1), 0L)
        c.prepare()
        c.play()
    }

    private fun currentTrack(c: MediaController): Track? {
        val item: MediaItem = c.currentMediaItem ?: return null
        val id = item.mediaId.toLongOrNull() ?: -1L
        return all.firstOrNull { it.id == id } ?: Track(
            id, item.mediaMetadata.title?.toString() ?: "Titre",
            item.mediaMetadata.artist?.toString() ?: "", "", 0L, 0L, 0L
        )
    }

    private fun updateMini() {
        val c = controller
        val t = if (c != null) currentTrack(c) else null
        mini.visibility = if (page == 0 || c?.isPlaying == true) View.VISIBLE else View.GONE
        if (t == null || c == null) {
            miniTitle.text = "Zoomplay"
            miniArtist.text = if (all.isEmpty()) "Aucune musique en cours" else "Appuie sur ▶ pour lancer ta musique"
            miniCover.setImageResource(R.drawable.logo)
            miniPlay.setImageResource(R.drawable.ic_play)
            miniProgress.progress = 0
            trackAdapter.setPlaying(-1L)
            return
        }
        miniTitle.text = t.title
        miniArtist.text = t.artist
        if (miniCover.tag != t.id) ArtLoader.load(this, t, miniCover, 128)
        miniPlay.setImageResource(if (c.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        trackAdapter.setPlaying(t.id)
    }

    // ---- Menus ----

    private fun trackMenu(t: Track, anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "Lire ensuite")
        m.menu.add(0, 2, 1, "Ajouter à la file")
        m.menu.add(0, 3, 2, if (store.isFav(t.id)) "Retirer des favoris" else "Ajouter aux favoris")
        m.menu.add(0, 4, 3, "Ajouter à une playlist")
        if (group?.pl != null) m.menu.add(0, 5, 4, "Retirer de la playlist")
        m.menu.add(0, 6, 5, "Renommer")
        m.menu.add(0, 7, 6, "Modifier les infos…")
        m.setOnMenuItemClickListener { mi ->
            val c = controller
            when (mi.itemId) {
                1 -> if (c != null && c.mediaItemCount > 0) {
                    c.addMediaItem(c.currentMediaItemIndex + 1, t.toMediaItem())
                    toast("Lu ensuite")
                } else play(listOf(t), 0, null)
                2 -> if (c != null && c.mediaItemCount > 0) {
                    c.addMediaItem(t.toMediaItem())
                    toast("Ajouté à la file")
                } else play(listOf(t), 0, null)
                3 -> { store.toggleFav(t.id); refresh() }
                4 -> pickPlaylist(t)
                5 -> group?.pl?.let { p ->
                    val pls = store.playlists()
                    val real = pls.firstOrNull { it.id == p.id }
                    real?.ids?.remove(t.id)
                    store.savePlaylists(pls)
                    group = real?.let { Entry(it.name, it.ids.size, it, byIds(it.ids)) }
                    refresh()
                }
                6 -> renameDialog(t)
                7 -> editTagsDialog(t)
            }
            true
        }
        m.show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun pickPlaylist(t: Track) {
        val pls = store.playlists()
        val names = pls.map { it.name }.toMutableList()
        names.add("+ Nouvelle playlist…")
        MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
            .setTitle("Ajouter à une playlist")
            .setItems(names.toTypedArray()) { _, i ->
                if (i == pls.size) askNewPlaylist(t)
                else {
                    val p = pls[i]
                    if (!p.ids.contains(t.id)) p.ids.add(t.id)
                    store.savePlaylists(pls)
                    toast("Ajouté à " + p.name)
                    refresh()
                }
            }
            .show()
    }

    private fun askNewPlaylist(t: Track?) {
        val et = EditText(this)
        et.hint = "Nom de la playlist"
        et.setTextColor(tc(R.attr.zText))
        et.setHintTextColor(tc(R.attr.zMuted))
        val pad = dp(20f).toInt()
        val box = android.widget.FrameLayout(this)
        box.setPadding(pad, pad / 2, pad, 0)
        box.addView(et)
        MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
            .setTitle("Nouvelle playlist")
            .setView(box)
            .setPositiveButton("Créer") { _, _ ->
                val name = et.text.toString().trim()
                if (name.isNotEmpty()) {
                    val pls = store.playlists()
                    val p = Store.Playlist(System.currentTimeMillis().toString(), name, ArrayList())
                    if (t != null) p.ids.add(t.id)
                    pls.add(p)
                    store.savePlaylists(pls)
                    refresh()
                }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun playlistMenu(p: Store.Playlist) {
        MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
            .setTitle(p.name)
            .setItems(arrayOf("Lire", "Supprimer")) { _, i ->
                if (i == 0) {
                    val l = byIds(p.ids)
                    if (l.isNotEmpty()) play(l, 0, null)
                } else {
                    val pls = store.playlists().filter { it.id != p.id }
                    store.savePlaylists(pls)
                    refresh()
                }
            }
            .show()
    }

    // ---- Éditeur d'infos (titre, artiste, album, année, pochette) ----

    private fun editTagsDialog(t: Track) {
        pendingCoverUri = null
        removeCover = false
        val pad = dp(20f).toInt()
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(pad, pad / 2, pad, 0)
        fun field(label: String, value: String, numeric: Boolean = false): EditText {
            val l = TextView(this)
            l.text = label
            l.textSize = 12f
            l.setTextColor(tc(R.attr.zMuted))
            l.setPadding(0, dp(10f).toInt(), 0, 0)
            box.addView(l)
            val e = EditText(this)
            e.setText(value)
            e.setSingleLine(true)
            e.setTextColor(tc(R.attr.zText))
            if (numeric) e.inputType = android.text.InputType.TYPE_CLASS_NUMBER
            box.addView(e)
            return e
        }
        val eTitle = field("Titre (renomme aussi le fichier)", t.title)
        val eArtist = field("Artiste", if (t.artist == "Artiste inconnu") "" else t.artist)
        val eAlbum = field("Album", t.album)
        val eYear = field("Année", if (t.year > 0) t.year.toString() else "", true)

        val cov = TextView(this)
        cov.text = if (t.cover.isNotEmpty()) "Pochette personnalisée · changer…" else "Choisir une pochette…"
        cov.textSize = 15f
        cov.setTextColor(tc(R.attr.zAccent))
        cov.setPadding(0, dp(16f).toInt(), 0, dp(6f).toInt())
        cov.setOnClickListener { coverLauncher.launch("image/*") }
        box.addView(cov)
        coverStatus = cov
        if (t.cover.isNotEmpty()) {
            val rm = TextView(this)
            rm.text = "Retirer la pochette (remet le logo)"
            rm.textSize = 14f
            rm.setTextColor(tc(R.attr.zMuted))
            rm.setPadding(0, dp(6f).toInt(), 0, dp(6f).toInt())
            rm.setOnClickListener {
                removeCover = true
                pendingCoverUri = null
                cov.text = "Pochette retirée ✓"
            }
            box.addView(rm)
        }
        val sv = ScrollView(this)
        sv.addView(box)
        MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
            .setTitle("Modifier les infos")
            .setView(sv)
            .setPositiveButton("Enregistrer") { _, _ ->
                saveTags(
                    t,
                    eTitle.text.toString().trim(),
                    eArtist.text.toString().trim(),
                    eAlbum.text.toString().trim(),
                    eYear.text.toString().trim().toIntOrNull()
                )
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun saveTags(t: Track, title: String, artist: String, album: String, year: Int?) {
        val uri = pendingCoverUri
        val rm = removeCover
        Thread {
            var cover: String? = null
            if (uri != null) cover = try { saveCover(t.id, uri) } catch (e: Exception) { null }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val all0 = store.metaOverrides()
                val m = all0[t.id] ?: Store.Meta()
                m.artist = if (artist.isEmpty() || artist == "Artiste inconnu") null else artist
                m.album = if (album.isEmpty()) null else album
                m.year = year
                if (rm) {
                    m.cover?.let { try { File(it).delete() } catch (e: Exception) {} }
                    m.cover = null
                } else if (cover != null) {
                    m.cover?.let { try { File(it).delete() } catch (e: Exception) {} }
                    m.cover = cover
                }
                all0[t.id] = m
                store.setMetaOverrides(all0)
                val nt = t.copy(
                    artist = m.artist ?: "Artiste inconnu",
                    album = m.album ?: "",
                    year = m.year ?: 0,
                    cover = m.cover ?: ""
                )
                this.all = this.all.map { if (it.id == t.id) nt else it }
                pushMetaToPlayer(nt)
                refresh()
                toast("Infos enregistrées")
                if (title.isNotEmpty() && title != t.title) applyFixes(listOf(Fix(nt, title)))
            }
        }.start()
    }

    /** Copie l'image choisie dans le dossier de l'application (600 px max) et renvoie son chemin. */
    private fun saveCover(id: Long, uri: Uri): String? {
        val dir = File(filesDir, "covers")
        dir.mkdirs()
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= 900) s *= 2
        val o2 = BitmapFactory.Options().apply { inSampleSize = s }
        val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o2) } ?: return null
        val k = 600f / maxOf(bmp.width, bmp.height)
        val out = if (k < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt(), (bmp.height * k).toInt(), true) else bmp
        val f = File(dir, id.toString() + "_" + System.currentTimeMillis() + ".jpg")
        f.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return f.absolutePath
    }

    /** Met à jour tout de suite le lecteur (notification, mini-lecteur) pour ce titre. */
    private fun pushMetaToPlayer(t: Track) {
        val c = controller ?: return
        for (i in 0 until c.mediaItemCount) {
            val item = c.getMediaItemAt(i)
            if (item.mediaId.toLongOrNull() != t.id) continue
            val nm = item.mediaMetadata.buildUpon()
                .setArtist(t.artist)
                .setAlbumTitle(t.album)
                .setArtworkUri(t.toMediaItem().mediaMetadata.artworkUri)
                .build()
            c.replaceMediaItem(i, item.buildUpon().setMediaMetadata(nm).build())
        }
        updateMini()
    }

    private fun renameDialog(t: Track) {
        if (hasAudioPermission().not()) return
        val et = EditText(this)
        et.setText(t.title)
        et.setSelectAllOnFocus(true)
        et.setTextColor(tc(R.attr.zText))
        val pad = dp(20f).toInt()
        val box = android.widget.FrameLayout(this)
        box.setPadding(pad, pad / 2, pad, 0)
        box.addView(et)
        MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
            .setTitle("Renommer le fichier")
            .setView(box)
            .setPositiveButton("Renommer") { _, _ ->
                val n = et.text.toString().trim()
                if (n.isNotEmpty() && n != t.title) applyFixes(listOf(Fix(t, n)))
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    // ---- Paramètres ----

    private fun buildSettings() {
        val box = findViewById<LinearLayout>(R.id.settingsBox)
        box.removeAllViews()
        val ui = SettingsUi(this, box)
        val styles = listOf("Classique", "Compact", "Détaillé", "Grille", "Cartes")
        val sizes = listOf("Petit", "Normal", "Grand")

        ui.section("Apparence")
        ui.row(R.drawable.ic_palette, "Thème", Themes.current(store).name) { themeDialog() }
        ui.row(R.drawable.ic_queue, "Style de la liste", styles[store.listStyle.coerceIn(0, 4)]) {
            ui.choose("Style de la liste", styles, store.listStyle) { store.listStyle = it; refresh(); buildSettings() }
        }
        ui.row(R.drawable.ic_edit, "Taille du texte", sizes[store.textSize.coerceIn(0, 2)]) {
            ui.choose("Taille du texte", sizes, store.textSize) { store.textSize = it; refresh(); buildSettings() }
        }
        ui.row(R.drawable.ic_tune, "Détails des titres", "Pochette, durée, artiste, deux lignes") {
            ui.checks("Détails des titres", listOf("Pochette", "Durée", "Artiste", "Titre sur deux lignes"),
                booleanArrayOf(store.showCover, store.showDuration, store.showArtist, store.twoLines)) { i, v ->
                when (i) {
                    0 -> store.showCover = v
                    1 -> store.showDuration = v
                    2 -> store.showArtist = v
                    else -> store.twoLines = v
                }
                refresh()
            }
        }

        ui.section("Lecture")
        ui.row(R.drawable.ic_repeat, "Fondu entre les chansons", Crossfader.label(store.fadeSec)) {
            Crossfader.dialog(this, store) { buildSettings() }
        }

        ui.section("Commandes vocales")
        ui.toggle(R.drawable.ic_mic, "Écouter « Zoom … »", "Play music, Next, Prev, Pause", store.micOn) { toggleMic() }

        ui.section("Ma bibliothèque")
        ui.row(R.drawable.ic_sort, "Statistiques d’écoute", "Les plus écoutées, récentes") {
            tab = 1; group = null; showPage(0); refresh()
        }
        ui.row(R.drawable.ic_copy, "Ranger ma musique", "Titres, doublons, artistes") {
            MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
                .setTitle("Ranger ma musique")
                .setItems(arrayOf("Corriger les titres", "Chercher les doublons", "Compléter les artistes manquants")) { _, i ->
                    when (i) {
                        0 -> findBadTitles()
                        1 -> findDuplicates()
                        else -> findMissingArtists()
                    }
                }
                .show()
        }
        ui.row(R.drawable.ic_refresh, "Actualiser", "Se fait aussi tout seul") {
            toast("Bibliothèque actualisée")
            if (hasAudioPermission()) scan() else requestPerms()
        }
        ui.row(R.drawable.ic_share, "Sauvegarder mes données", "Playlists, favoris, réglages") {
            val d = SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date())
            backupLauncher.launch("zoomplay-sauvegarde-$d.zip")
        }
        ui.row(R.drawable.ic_repeat, "Restaurer une sauvegarde", "Depuis un fichier .zip") {
            restoreLauncher.launch(arrayOf("*/*"))
        }

        ui.section("Téléchargements")
        ui.row(R.drawable.ic_download, "Mettre à jour le moteur",
            "À faire si un site ne marche plus · " + Engine.versionLabel(this)) {
            toast("Mise à jour du moteur…")
            Thread {
                val msg = Engine.update(applicationContext, force = true)
                runOnUiThread { if (!isDestroyed) { toast(msg); if (page == 3) buildSettings() } }
            }.start()
        }

        val v = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "" }
        ui.section("Application")
        ui.row(R.drawable.ic_refresh, "Chercher une mise à jour", "Version installée : $v") {
            toast("Vérification…")
            Updater.check(this, force = true) { msg -> if (!isDestroyed) toast(msg) }
        }
        ui.note("Zoomplay " + v)
    }

    // ---- Artistes manquants ----

    private class MG(var artist: String, val tracks: List<Track>, val prefix: Boolean) {
        var on = true
    }

    /** « Fally Ipupa - Eloko Oyo » -> ("Fally Ipupa", "Eloko Oyo"), sinon null. */
    private fun artistPrefix(title: String): Pair<String, String>? {
        val i = title.indexOf(" - ")
        if (i < 2) return null
        val l = title.substring(0, i).trim()
        val r = title.substring(i + 3).trim()
        if (l.length !in 2..40 || r.isEmpty()) return null
        if (l.all { it.isDigit() || it == '.' || it == ' ' }) return null
        return Pair(l, r)
    }

    private fun findMissingArtists() {
        if (!hasAudioPermission()) { requestPerms(); return }
        toast("Analyse des artistes…")
        val snap = all
        Thread {
            val groups = buildArtistGroups(snap)
            runOnUiThread { if (!isDestroyed) showArtistGroups(groups) }
        }.start()
    }

    private fun buildArtistGroups(src: List<Track>): List<MG> {
        val unknown = src.filter { it.artist == "Artiste inconnu" }
        val out = ArrayList<MG>()
        val used = HashSet<Long>()

        // 1) même nom d'artiste écrit au début du titre
        val byPrefix = HashMap<String, MutableList<Track>>()
        val names = HashMap<String, MutableMap<String, Int>>()
        for (t in unknown) {
            val p = artistPrefix(t.title) ?: continue
            val k = p.first.lowercase().replace(Regex("\\s+"), " ")
            byPrefix.getOrPut(k) { ArrayList() }.add(t)
            val m = names.getOrPut(k) { HashMap() }
            m[p.first] = (m[p.first] ?: 0) + 1
        }
        for ((k, l) in byPrefix) {
            if (l.size < 2) continue
            val nm = names[k]?.maxByOrNull { it.value }?.key ?: continue
            out.add(MG(nm, l, true))
            l.forEach { used.add(it.id) }
        }

        // 2) même titre
        fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        val allByTitle = src.groupBy { norm(it.title) }
        val remaining = unknown.filter { !used.contains(it.id) }.groupBy { norm(it.title) }
        for ((k, l) in remaining) {
            if (k.isEmpty()) continue
            val others = (allByTitle[k] ?: emptyList()).filter { it.artist != "Artiste inconnu" }
            if (l.size < 2 && others.isEmpty()) continue
            val sug = others.groupBy { it.artist }.maxByOrNull { it.value.size }?.key ?: ""
            val g = MG(sug, l, false)
            g.on = sug.isNotEmpty()
            out.add(g)
        }
        return out.sortedByDescending { it.tracks.size }
    }

    private fun showArtistGroups(groups: List<MG>) {
        if (groups.isEmpty()) {
            MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
                .setTitle("Rien à compléter")
                .setMessage("Aucun groupe de chansons sans artiste n'a été trouvé.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val pad = dp(14f).toInt()
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(pad, 0, pad, 0)
        var strip: CheckBox? = null
        if (groups.any { it.prefix }) {
            val cb = CheckBox(this)
            cb.text = "Retirer « Artiste - » du titre (renomme aussi le fichier)"
            cb.setTextColor(tc(R.attr.zText))
            cb.textSize = 13f
            box.addView(cb)
            strip = cb
        }
        val edits = ArrayList<Pair<EditText, MG>>()
        for (g in groups) {
            val head = CheckBox(this)
            head.text = g.tracks.size.toString() + " chanson(s) · " + (if (g.prefix) "nom trouvé dans le titre" else "même titre")
            head.setTextColor(tc(R.attr.zAccent))
            head.textSize = 13f
            head.isChecked = g.on
            head.setOnCheckedChangeListener { _, v -> g.on = v }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(12f).toInt()
            box.addView(head, lp)
            val et = EditText(this)
            et.setText(g.artist)
            et.hint = "Nom de l'artiste"
            et.setSingleLine(true)
            et.setTextColor(tc(R.attr.zText))
            et.setHintTextColor(tc(R.attr.zMuted))
            box.addView(et)
            val lst = TextView(this)
            val shownT = g.tracks.take(4).joinToString("\n") { "• " + it.title }
            lst.text = shownT + (if (g.tracks.size > 4) "\n… +" + (g.tracks.size - 4) + " autre(s)" else "")
            lst.textSize = 12f
            lst.setTextColor(tc(R.attr.zMuted))
            box.addView(lst)
            edits.add(Pair(et, g))
        }
        val sv = ScrollView(this)
        sv.addView(box)
        val wrap = LinearLayout(this)
        wrap.addView(sv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(400f).toInt()))
        MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
            .setTitle(groups.size.toString() + " groupe(s) sans artiste")
            .setView(wrap)
            .setPositiveButton("Appliquer") { _, _ ->
                for ((et, g) in edits) g.artist = et.text.toString().trim()
                applyArtistGroups(groups.filter { it.on && it.artist.isNotBlank() }, strip?.isChecked == true)
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun applyArtistGroups(groups: List<MG>, strip: Boolean) {
        if (groups.isEmpty()) { toast("Aucun groupe coché"); return }
        val mo = store.metaOverrides()
        val changed = HashMap<Long, Track>()
        val fixes = ArrayList<Fix>()
        for (g in groups) {
            val a = g.artist.trim()
            for (t in g.tracks) {
                val m = mo[t.id] ?: Store.Meta()
                m.artist = a
                mo[t.id] = m
                val nt = t.copy(artist = a)
                changed[t.id] = nt
                if (strip && g.prefix) {
                    artistPrefix(t.title)?.let { p -> fixes.add(Fix(nt, p.second)) }
                }
            }
        }
        store.setMetaOverrides(mo)
        all = all.map { changed[it.id] ?: it }
        changed.values.forEach { pushMetaToPlayer(it) }
        refresh()
        toast("Artiste ajouté à " + changed.size + " chanson(s)")
        if (fixes.isNotEmpty()) applyFixes(fixes)
    }

    // ---- Sauvegarde ----

    private fun doBackup(u: Uri) {
        val snapshot = all
        Thread {
            val ok = try {
                contentResolver.openOutputStream(u)?.use { BackupManager.export(this, store, snapshot, it) }
                true
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                if (!isDestroyed) toast(if (ok) "Sauvegarde enregistrée" else "Sauvegarde impossible")
            }
        }.start()
    }

    private fun confirmRestore(u: Uri) {
        MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
            .setTitle("Restaurer la sauvegarde ?")
            .setMessage("Tes playlists, favoris, statistiques, infos modifiées et réglages actuels seront remplacés par ceux de la sauvegarde.")
            .setPositiveButton("Restaurer") { _, _ -> doRestore(u) }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun doRestore(u: Uri) {
        val snapshot = all
        Thread {
            var res: BackupManager.Result? = null
            var err: String? = null
            try {
                val lib = if (snapshot.isEmpty() && hasAudioPermission()) Library.scan(this) else snapshot
                contentResolver.openInputStream(u)?.use { res = BackupManager.restore(this, store, lib, it) }
            } catch (e: Exception) {
                err = e.message ?: "Fichier illisible"
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val r = res
                if (r == null) {
                    toast("Restauration impossible : " + (err ?: "fichier illisible"))
                } else {
                    MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
                        .setTitle("Sauvegarde restaurée")
                        .setMessage(
                            r.playlists.toString() + " playlist(s), " + r.favorites.toString() + " favori(s) retrouvés.\n" +
                                r.matched.toString() + " chanson(s) reconnue(s)" +
                                (if (r.missing > 0) ", " + r.missing.toString() + " introuvable(s) sur ce téléphone (ignorées)." else ".")
                        )
                        .setPositiveButton("OK") { _, _ -> recreate() }
                        .setOnCancelListener { recreate() }
                        .show()
                }
            }
        }.start()
    }

    // ---- Ouvrir avec ----

    private var pendingOpen: Uri? = null

    private fun handleViewIntent(i: Intent?) {
        if (i?.action != Intent.ACTION_VIEW) return
        val u = i.data ?: return
        setIntent(Intent(this, MainActivity::class.java))
        if (controller == null) pendingOpen = u else openUri(u)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        fromBrowser = intent.getBooleanExtra(EXTRA_FROM_BROWSER, false)
        if (intent.hasExtra(EXTRA_PAGE)) showPage(intent.getIntExtra(EXTRA_PAGE, 0))
        handleViewIntent(intent)
    }

    private fun openUri(u: Uri) {
        val c = controller ?: run { pendingOpen = u; return }
        if (u.authority == "media") {
            val id = u.lastPathSegment?.toLongOrNull()
            val idx = all.indexOfFirst { it.id == id }
            if (idx >= 0) {
                play(all, idx, null)
                startActivity(Intent(this, PlayerActivity::class.java))
                return
            }
        }
        var name = "Titre"
        try {
            contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) name = it.getString(0) ?: name
            }
        } catch (e: Exception) {
        }
        if (name == "Titre") name = u.lastPathSegment ?: name
        val title = name.substringBeforeLast('.', name)
        val item = MediaItem.Builder()
            .setMediaId(u.toString())
            .setUri(u)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(u).build())
            .setMediaMetadata(
                androidx.media3.common.MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist("Artiste inconnu")
                    .build()
            )
            .build()
        c.setMediaItems(listOf(item), 0, 0L)
        c.prepare()
        c.play()
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    // ---- Thèmes ----

    private fun themeDialog() {
        val cur = store.theme
        val pad = dp(8f).toInt()
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(pad * 2, pad, pad * 2, pad)
        var dlg: androidx.appcompat.app.AlertDialog? = null
        Themes.all.forEachIndexed { i, t ->
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = android.view.Gravity.CENTER_VERTICAL
            row.setPadding(0, pad, 0, pad)
            val sw = View(this)
            val bgc = android.graphics.drawable.GradientDrawable()
            bgc.shape = android.graphics.drawable.GradientDrawable.OVAL
            bgc.setColor(t.bg)
            bgc.setStroke(dp(2f).toInt(), t.accent)
            val inner = android.graphics.drawable.GradientDrawable()
            inner.shape = android.graphics.drawable.GradientDrawable.OVAL
            inner.setColor(t.accent)
            val ld = android.graphics.drawable.LayerDrawable(arrayOf(bgc, inner))
            ld.setLayerInset(1, dp(11f).toInt(), dp(11f).toInt(), dp(11f).toInt(), dp(11f).toInt())
            sw.background = ld
            row.addView(sw, LinearLayout.LayoutParams(dp(36f).toInt(), dp(36f).toInt()))
            val tv = TextView(this)
            tv.text = t.name + (if (t.dark) "" else "  (clair)") + (if (i == cur) "  ✓" else "")
            tv.setTextColor(tc(if (i == cur) R.attr.zAccent else R.attr.zText))
            tv.textSize = 16f
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.marginStart = dp(14f).toInt()
            row.addView(tv, lp)
            row.setOnClickListener {
                store.theme = i
                dlg?.dismiss()
                recreate()
            }
            box.addView(row)
        }
        val sv = ScrollView(this)
        sv.addView(box)
        dlg = MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
            .setTitle("Thème (" + Themes.all.size + " styles)")
            .setView(sv)
            .setNegativeButton("Fermer", null)
            .show()
    }

    // ---- Titres mal rédigés ----

    private fun findBadTitles() {
        if (!hasAudioPermission()) { requestPerms(); return }
        toast("Analyse des titres…")
        Thread {
            val fixes = all.filter { TitleFix.needsFix(it.title) }.map { Fix(it, TitleFix.clean(it.title)) }
            runOnUiThread { if (!isDestroyed) showFixes(fixes) }
        }.start()
    }

    private fun showFixes(fixes: List<Fix>) {
        if (fixes.isEmpty()) {
            MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
                .setTitle("Tout est correct")
                .setMessage("Aucun titre ne commence par une minuscule ou un tiret, ne finit par (0), (1)…, ne contient « Audio », « Vidéo » ou « Clip officiel », ni de caractères inutiles.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val adapter = FixAdapter(fixes)
        val rv = RecyclerView(this)
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter
        val pad = dp(16f).toInt()
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(pad, 0, pad, 0)
        box.addView(rv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(380f).toInt()))
        val dlg = MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
            .setTitle(fixes.size.toString() + " titre(s) à corriger")
            .setMessage("Tout est coché : appuie sur « Tout corriger » pour renommer d'un coup, ou décoche et modifie les noms à la main.")
            .setView(box)
            .setNegativeButton("Annuler", null)
            .setNeutralButton("Tout décocher", null)
            .setPositiveButton("Tout corriger", null)
            .show()
        var allOn = true
        dlg.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
            allOn = !allOn
            adapter.setAll(allOn)
            (it as TextView).text = if (allOn) "Tout décocher" else "Tout cocher"
        }
        dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val sel = fixes.filter { it.checked && TitleFix.sanitize(it.newTitle).isNotEmpty() }
            if (sel.isEmpty()) {
                toast("Aucun titre coché")
            } else {
                dlg.dismiss()
                applyFixes(sel)
            }
        }
    }

    private fun applyFixes(list: List<Fix>) {
        pendingRename = list
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val pi = MediaStore.createWriteRequest(contentResolver, list.map { it.t.uri })
                writeLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            } catch (e: Exception) {
                toast("Renommage impossible")
            }
        } else {
            runRename(list)
        }
    }

    private fun runRename(list: List<Fix>) {
        Thread {
            var ok = 0
            var failed = 0
            var recoverable: IntentSender? = null
            val rest = ArrayList<Fix>()
            val done = HashMap<Long, Pair<String, String>>()
            for (f in list) {
                if (recoverable != null) { rest.add(f); continue }
                try {
                    val res = renameOne(f)
                    if (res != null) { ok++; done[f.t.id] = res } else failed++
                } catch (e: SecurityException) {
                    if (Build.VERSION.SDK_INT >= 29 && e is RecoverableSecurityException) {
                        recoverable = e.userAction.actionIntent.intentSender
                        rest.add(f)
                    } else failed++
                } catch (e: Exception) {
                    failed++
                }
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                applyRenamed(done)
                val r = recoverable
                if (r != null) {
                    pendingRename = rest
                    writeLauncher.launch(IntentSenderRequest.Builder(r).build())
                } else {
                    toast(ok.toString() + " fichier(s) renommé(s)" + (if (failed > 0) ", $failed échec(s)" else ""))
                    scan()
                }
            }
        }.start()
    }

    /** Affiche tout de suite les nouveaux noms (liste, mini-lecteur, notification), sans attendre le rescan. */
    private fun applyRenamed(done: Map<Long, Pair<String, String>>) {
        if (done.isEmpty()) return
        val ov = HashMap(store.titleOverrides())
        for ((id, d) in done) ov[id] = d.first
        store.setTitleOverrides(ov)
        all = all.map {
            val d = done[it.id]
            if (d != null) it.copy(title = d.first, displayName = d.second) else it
        }
        refresh()
        val c = controller ?: return
        for (i in 0 until c.mediaItemCount) {
            val item = c.getMediaItemAt(i)
            val id = item.mediaId.toLongOrNull() ?: continue
            val d = done[id] ?: continue
            c.replaceMediaItem(
                i,
                item.buildUpon()
                    .setMediaMetadata(item.mediaMetadata.buildUpon().setTitle(d.first).build())
                    .build()
            )
        }
        updateMini()
    }

    private fun renameOne(f: Fix): Pair<String, String>? {
        val name = TitleFix.sanitize(f.newTitle)
        if (name.isEmpty()) return null
        val ext = f.t.displayName.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        val newFile = name + ext
        if (newFile == f.t.displayName && name == f.t.title) return Pair(name, newFile)
        val cv = ContentValues()
        cv.put(MediaStore.Audio.Media.DISPLAY_NAME, newFile)
        cv.put(MediaStore.Audio.Media.TITLE, name)
        if (Build.VERSION.SDK_INT >= 29) {
            return if (contentResolver.update(f.t.uri, cv, null, null) > 0) Pair(name, newFile) else null
        }
        val old = File(f.t.path)
        if (!old.exists()) return null
        val dest = File(old.parentFile, newFile)
        if (dest.exists() && dest.absolutePath != old.absolutePath) return null
        if (dest.absolutePath != old.absolutePath && !old.renameTo(dest)) return null
        @Suppress("DEPRECATION")
        cv.put(MediaStore.Audio.Media.DATA, dest.absolutePath)
        val n = contentResolver.update(f.t.uri, cv, null, null)
        MediaScannerConnection.scanFile(this, arrayOf(dest.absolutePath), null, null)
        return if (n > 0) Pair(name, newFile) else null
    }

    // ---- Doublons ----

    private fun findDuplicates() {
        if (!hasAudioPermission()) { requestPerms(); return }
        toast("Recherche des doublons…")
        Thread {
            val groups = Duplicates.find(all)
            runOnUiThread { if (!isDestroyed) showDuplicates(groups) }
        }.start()
    }

    private fun showDuplicates(groups: List<List<Track>>) {
        if (groups.isEmpty()) {
            MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
                .setTitle("Aucun doublon")
                .setMessage("Aucun titre en double n'a été trouvé dans ta bibliothèque.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val fmt = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
        val pad = dp(16f).toInt()
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(pad, pad / 2, pad, 0)
        val boxes = ArrayList<Pair<CheckBox, Track>>()
        groups.forEachIndexed { gi, g ->
            val h = TextView(this)
            h.text = "Doublon " + (gi + 1) + " · " + g.size + " fichiers"
            h.setTextColor(tc(R.attr.zAccent))
            h.textSize = 13f
            h.setPadding(0, pad / 2, 0, 0)
            box.addView(h)
            g.forEachIndexed { i, t ->
                val cb = CheckBox(this)
                cb.text = t.title + "\n" + fmtTime(t.durationMs) + " · ajouté le " + fmt.format(Date(t.dateAdded * 1000)) +
                    (if (i == 0) " · à garder" else "")
                cb.setTextColor(tc(R.attr.zText))
                cb.textSize = 14f
                cb.isChecked = i > 0
                box.addView(cb)
                boxes.add(Pair(cb, t))
            }
        }
        val sv = ScrollView(this)
        sv.addView(box)
        val wrap = LinearLayout(this)
        wrap.addView(sv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(380f).toInt()))
        val total = groups.sumOf { it.size - 1 }
        MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
            .setTitle(groups.size.toString() + " doublon(s) trouvé(s)")
            .setMessage("Tout est coché sauf le plus ancien de chaque groupe. Appuie sur « Tout supprimer » pour effacer les $total doublons, ou décoche ceux à garder.")
            .setView(wrap)
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Tout supprimer") { _, _ ->
                val sel = boxes.filter { it.first.isChecked }.map { it.second }
                if (sel.isEmpty()) {
                    toast("Aucun fichier coché")
                } else {
                    MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
                        .setTitle("Supprimer " + sel.size + " fichier(s) ?")
                        .setMessage("Les fichiers seront effacés définitivement du téléphone.")
                        .setNegativeButton("Annuler", null)
                        .setPositiveButton("Supprimer") { _, _ -> deleteTracks(sel) }
                        .show()
                }
            }
            .show()
    }

    private fun deleteTracks(ts: List<Track>) {
        if (ts.isEmpty()) return
        pendingDelete = ts
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val pi = MediaStore.createDeleteRequest(contentResolver, ts.map { it.uri })
                deleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                return
            }
        } catch (e: Exception) {
            toast("Suppression impossible")
            return
        }
        Thread {
            var recoverable: IntentSender? = null
            var done = 0
            val rest = ArrayList<Track>()
            for (t in ts) {
                if (recoverable != null) { rest.add(t); continue }
                try {
                    done += contentResolver.delete(t.uri, null, null)
                } catch (e: SecurityException) {
                    if (Build.VERSION.SDK_INT >= 29 && e is RecoverableSecurityException) {
                        recoverable = e.userAction.actionIntent.intentSender
                        rest.add(t)
                    }
                } catch (e: Exception) {
                }
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val r = recoverable
                if (r != null) {
                    pendingDelete = rest
                    deleteLauncher.launch(IntentSenderRequest.Builder(r).build())
                } else {
                    toast("$done fichier(s) supprimé(s)")
                    scan()
                }
            }
        }.start()
    }

    // ---- Micro permanent ----

    private fun toggleMic() {
        if (store.micOn) {
            store.micOn = false
            startService(Intent(this, VoiceService::class.java).setAction(VoiceService.ACTION_STOP))
            updateMicUi()
            toast("Micro désactivé")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
                .setTitle("Reconnaissance vocale absente")
                .setMessage("Ton téléphone n'a pas de service de reconnaissance vocale. Installe ou active « Google » (application Google) puis réessaie.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        if (!hasMicPermission()) {
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        startVoice()
        batteryHint()
    }

    private fun startVoice() {
        store.micOn = true
        try {
            ContextCompat.startForegroundService(this, Intent(this, VoiceService::class.java))
        } catch (e: Exception) {
            store.micOn = false
            toast("Impossible de démarrer le micro")
        }
        updateMicUi()
    }

    private fun updateMicUi() {
        val on = store.micOn
        findViewById<ImageView>(R.id.micIcon).setColorFilter(tc(if (on) R.attr.zAccent else R.attr.zMuted))
        findViewById<TextView>(R.id.micText).text = if (on) "Voix activée" else "Voix"
        btnMic.contentDescription = if (on) "Commandes vocales activées" else "Activer les commandes vocales"
        if (page == 3) buildSettings()
    }

    private fun batteryHint() {
        val sp = getSharedPreferences("zoomplay_ui", MODE_PRIVATE)
        if (sp.getBoolean("batteryHintShown", false)) return
        sp.edit().putBoolean("batteryHintShown", true).apply()
        MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
            .setTitle("Micro activé")
            .setMessage(
                "Zoomplay t'écoute maintenant : dis « Zoom Play music », « Zoom Next », « Zoom Prev » ou « Zoom Pause ».\n\n" +
                    "Pour que l'écoute ne soit pas coupée écran éteint, autorise Zoomplay à fonctionner sans restriction de batterie."
            )
            .setPositiveButton("Régler la batterie") { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
            }
            .setNegativeButton("Plus tard", null)
            .show()
    }
}
