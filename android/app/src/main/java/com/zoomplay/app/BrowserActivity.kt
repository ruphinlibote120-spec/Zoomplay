package com.zoomplay.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.security.NetworkSecurityPolicy
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONObject

/** Navigateur de Zoomplay : on parcourt un site, le bouton s'allume quand une vidéo ou un son est repéré. */
class BrowserActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_URL = "url"

        /** Rouvre le navigateur là où il était, ou sur [url]. */
        fun open(ctx: Context, url: String = "") {
            ctx.startActivity(Intent(ctx, BrowserActivity::class.java).putExtra(EXTRA_URL, url)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }

    private lateinit var web: WebView
    private lateinit var address: EditText
    private lateinit var home: View
    private lateinit var bar: ProgressBar
    private lateinit var button: View
    private lateinit var badge: TextView
    private lateinit var queue: TextView
    private lateinit var full: FrameLayout
    private var fullBack: WebChromeClient.CustomViewCallback? = null

    /** Médias repérés sur la page affichée, dans l'ordre d'arrivée. */
    private val found = LinkedHashMap<String, WebMedia>()
    private var playing = ""
    @Volatile private var pageUrl = ""
    @Volatile private var agent = ""

    private val ui = Handler(Looper.getMainLooper())
    private val scan = object : Runnable {
        override fun run() {
            look()
            ui.postDelayed(this, 1500)
        }
    }
    private val jobs: () -> Unit = { renderQueue() }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(Themes.current(Store(this)).styleRes)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_browser)
        web = findViewById(R.id.bWeb)
        address = findViewById(R.id.bAddress)
        home = findViewById(R.id.bHome)
        bar = findViewById(R.id.bProgress)
        button = findViewById(R.id.bDownload)
        badge = findViewById(R.id.bCount)
        queue = findViewById(R.id.bQueue)
        full = findViewById(R.id.bFull)

        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            // sans la mention « wv », les sites affichent leur page mobile habituelle
            userAgentString = userAgentString.replace("; wv)", ")")
        }
        agent = web.settings.userAgentString
        web.webViewClient = Client()
        web.webChromeClient = Chrome()
        web.setDownloadListener { url, _, disposition, mime, _ -> directFile(url, disposition, mime) }

        address.setOnEditorActionListener { _, action, event ->
            if (action == EditorInfo.IME_ACTION_GO || event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN) {
                if (address.text.isNotBlank()) load(Sites.address(address.text.toString()))
                true
            } else false
        }
        findViewById<View>(R.id.bClose).setOnClickListener { finish() }
        findViewById<View>(R.id.bReload).setOnClickListener { if (home.visibility != View.VISIBLE) web.reload() }
        findViewById<View>(R.id.bList).setOnClickListener {
            // sans fermer le navigateur : « retour » y ramène
            startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_PAGE, 2)
                .putExtra(MainActivity.EXTRA_FROM_BROWSER, true).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
        findViewById<View>(R.id.bMore).setOnClickListener { menu(it) }
        button.setOnClickListener { download() }
        Sites.tiles(this, findViewById(R.id.bSites)) { load(it) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    fullBack != null -> leaveFull()
                    home.visibility != View.VISIBLE && web.canGoBack() -> web.goBack()
                    home.visibility != View.VISIBLE -> showHome()
                    else -> finish()
                }
            }
        })

        val restored = savedInstanceState != null && web.restoreState(savedInstanceState) != null
        val asked = intent.getStringExtra(EXTRA_URL).orEmpty()
        when {
            restored -> { home.visibility = View.GONE; setPage(web.url.orEmpty()) }
            asked.isNotBlank() -> load(Sites.address(asked))
            else -> showHome()
        }
        renderButton()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val asked = intent.getStringExtra(EXTRA_URL).orEmpty()
        if (asked.isNotBlank()) load(Sites.address(asked))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (home.visibility != View.VISIBLE) web.saveState(outState)
    }

    override fun onStart() {
        super.onStart()
        Jobs.listen(jobs)
        renderQueue()
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
        ui.post(scan)
    }

    override fun onPause() {
        ui.removeCallbacks(scan)
        super.onPause()
    }

    override fun onStop() {
        // le son d'une page ne continue pas quand on quitte le navigateur
        web.evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(m){m.pause()})", null)
        web.onPause()
        Jobs.unlisten(jobs)
        super.onStop()
    }

    override fun onDestroy() {
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
        super.onDestroy()
    }

    // ---- Navigation ----

    private fun load(url: String) {
        home.visibility = View.GONE
        hideKeyboard()
        setPage(url)
        web.loadUrl(secure(url))
    }

    /** L'application refuse les pages non chiffrées : on demande la version https. */
    private fun secure(url: String): String =
        if (url.startsWith("http://") && !NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted)
            "https://" + url.removePrefix("http://") else url

    private fun showHome() {
        web.stopLoading()
        web.loadUrl("about:blank")
        web.clearHistory()
        home.visibility = View.VISIBLE
        bar.visibility = View.GONE
        setPage("")
        address.setText("")
    }

    private fun setPage(url: String) {
        val u = if (url == "about:blank") "" else url
        if (u.substringBefore('#') != pageUrl.substringBefore('#')) {
            found.clear()
            playing = ""
        }
        pageUrl = u
        if (!address.hasFocus()) address.setText(u)
        renderButton()
    }

    private fun hideKeyboard() {
        address.clearFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(address.windowToken, 0)
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val u = request.url.toString()
            if (u.startsWith("https://")) return false
            if (u.startsWith("http://")) {
                val s = secure(u)
                if (s == u) return false
                view.loadUrl(s)
                return true
            }
            // intent:, market:, fb:… on reste dans le navigateur, sur la page de repli s'il y en a une
            if (u.startsWith("intent:")) {
                val back = try { Intent.parseUri(u, Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url") } catch (e: Exception) { null }
                if (back != null && back.startsWith("https://")) view.loadUrl(back)
            }
            return true
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val u = request.url.toString()
            val kind = WebMedia.kindOf(u)
            if (kind != null) {
                val page = pageUrl
                ui.post { if (page == pageUrl && pageUrl.isNotEmpty()) add(u, kind, view.title.orEmpty()) }
            }
            return null
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (url != "about:blank" && home.visibility != View.VISIBLE) {
                // nouveau document : rien de l'ancienne page ne doit rester
                found.clear()
                playing = ""
                setPage(url)
            }
        }

        // les sites comme YouTube changent de page sans tout recharger
        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            if (url != "about:blank" && home.visibility != View.VISIBLE) setPage(url)
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onProgressChanged(view: WebView, progress: Int) {
            bar.progress = progress
            bar.visibility = if (progress < 100 && home.visibility != View.VISIBLE) View.VISIBLE else View.GONE
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (fullBack != null) { callback.onCustomViewHidden(); return }
            fullBack = callback
            full.addView(view, FrameLayout.LayoutParams(-1, -1))
            full.visibility = View.VISIBLE
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            WindowCompat.getInsetsController(window, full).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }

        override fun onHideCustomView() = leaveFull()
    }

    private fun leaveFull() {
        val back = fullBack ?: return
        fullBack = null
        full.removeAllViews()
        full.visibility = View.GONE
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        WindowCompat.getInsetsController(window, full).show(WindowInsetsCompat.Type.systemBars())
        back.onCustomViewHidden()
    }

    // ---- Détection ----

    private fun add(url: String, kind: String, title: String) {
        val key = url.substringBefore('?').takeIf { WebMedia.extension(url, kind) != null } ?: url
        val isNew = !found.containsKey(key)
        if (isNew && found.size >= 30) return
        // l'adresse la plus récente : certaines expirent
        found[key] = WebMedia(url, kind, pageUrl, agent, title)
        if (isNew) renderButton()
    }

    /** Les lecteurs vidéo et audio de la page, y compris ceux que l'adresse seule ne trahit pas. */
    private fun look() {
        if (home.visibility == View.VISIBLE || pageUrl.isEmpty()) return
        val page = pageUrl
        web.evaluateJavascript(
            "(function(){var r=[];document.querySelectorAll('video,audio').forEach(function(m){" +
                "var k=m.tagName==='AUDIO'?'audio':'video',on=!m.paused;var s=m.currentSrc||m.src;" +
                "if(s)r.push([s,k,on]);else m.querySelectorAll('source').forEach(function(c){if(c.src)r.push([c.src,k,on])})});" +
                "return {page:location.href,media:r}})()"
        ) { json ->
            if (page != pageUrl || isDestroyed) return@evaluateJavascript
            try {
                val answer = JSONObject(json ?: "{}")
                // tant que la nouvelle page n'est pas là, ce sont les lecteurs de l'ancienne qui répondent
                if (answer.optString("page").substringBefore('#') != page.substringBefore('#')) return@evaluateJavascript
                val a = answer.optJSONArray("media") ?: return@evaluateJavascript
                for (i in 0 until a.length()) {
                    val m = a.getJSONArray(i)
                    val url = m.getString(0)
                    if (!url.startsWith("http")) continue // « blob: » : flux assemblé par la page, repéré à ses requêtes
                    val host = Uri.parse(url).host.orEmpty()
                    if (host.endsWith("googlevideo.com")) continue
                    val kind = WebMedia.kindOf(url) ?: m.getString(1)
                    add(url, kind, web.title.orEmpty())
                    if (m.getBoolean(2)) playing = url
                }
            } catch (e: Exception) {
            }
        }
    }

    /** La vidéo en cours d'abord, puis les listes de lecture, les vidéos et les sons. */
    private fun ordered(): List<WebMedia> {
        val order = listOf(WebMedia.STREAM, WebMedia.VIDEO, WebMedia.AUDIO)
        return found.values.sortedWith(compareBy<WebMedia> { if (it.url == playing) 0 else 1 }.thenBy { order.indexOf(it.kind) })
    }

    private fun renderButton() {
        val page = WebMedia.isVideoPage(pageUrl)
        val n = maxOf(found.size, if (page) 1 else 0)
        button.visibility = if (pageUrl.isEmpty()) View.GONE else View.VISIBLE
        button.setBackgroundResource(if (n > 0) R.drawable.bg_cta else R.drawable.bg_pill)
        findViewById<android.widget.ImageView>(R.id.bDownloadIcon).setColorFilter(tc(if (n > 0) R.attr.zAccentInk else R.attr.zMuted))
        badge.visibility = if (n > 0) View.VISIBLE else View.GONE
        badge.text = n.toString()
        button.contentDescription = if (n > 0) "Télécharger ($n trouvé)" else "Télécharger"
    }

    private fun renderQueue() {
        val n = Jobs.snapshot(this).count { it.status == Job.RUNNING || it.status == Job.WAITING }
        queue.visibility = if (n > 0) View.VISIBLE else View.GONE
        queue.text = n.toString()
    }

    // ---- Téléchargement ----

    private fun analysePage() {
        WebMedia.pending = null
        startActivity(Intent(this, ShareActivity::class.java).putExtra(Intent.EXTRA_TEXT, pageUrl))
    }

    private fun take(m: WebMedia) {
        WebMedia.pending = m
        startActivity(Intent(this, ShareActivity::class.java).putExtra(Intent.EXTRA_TEXT, m.url))
    }

    private fun label(m: WebMedia): String {
        val kind = when (m.kind) { WebMedia.AUDIO -> "Son"; WebMedia.STREAM -> "Vidéo (flux)"; else -> "Vidéo" }
        val name = (Uri.parse(m.url).lastPathSegment ?: "").takeIf { WebMedia.extension(m.url, m.kind) != null }
        val ext = WebMedia.extension(m.url, m.kind)?.uppercase()
        val now = if (m.url == playing) " · en cours de lecture" else ""
        return listOfNotNull(kind, ext).joinToString(" ") + now + (name?.let { "\n" + it.takeLast(40) } ?: "")
    }

    private fun download() {
        if (pageUrl.isEmpty()) return
        val page = WebMedia.isVideoPage(pageUrl)
        val files = ordered().take(8)
        val youtube = Links.platform(pageUrl) == "YouTube"
        when {
            page && (youtube || files.isEmpty()) -> analysePage()
            !page && files.size == 1 -> take(files[0])
            files.isEmpty() -> MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
                .setTitle("Rien trouvé pour l’instant")
                .setMessage("Lancez la vidéo ou le son : le bouton s’allume dès qu’il est repéré. Sur certains sites, il faut d’abord ouvrir la vidéo.")
                .setPositiveButton("Analyser la page") { _, _ -> analysePage() }
                .setNegativeButton("Fermer", null)
                .show()
            else -> {
                val names = ArrayList<String>()
                if (page) names.add("Vidéo de cette page\nChoisir la qualité")
                files.forEach { names.add(label(it)) }
                if (!page) names.add("Analyser toute la page")
                MaterialAlertDialogBuilder(this, R.style.ZoomDialog)
                    .setTitle("Que télécharger ?")
                    .setItems(names.toTypedArray()) { _, i ->
                        val f = i - (if (page) 1 else 0)
                        if (f in files.indices) take(files[f]) else analysePage()
                    }
                    .show()
            }
        }
    }

    /** Le site propose lui-même un fichier à télécharger. */
    private fun directFile(url: String, disposition: String?, mime: String?) {
        if (!url.startsWith("http")) { toast("Ce fichier ne peut pas être téléchargé"); return }
        val m = mime.orEmpty().lowercase()
        val kind = when {
            m.startsWith("video/") -> WebMedia.VIDEO
            m.startsWith("audio/") -> WebMedia.AUDIO
            m.startsWith("image/") -> WebMedia.IMAGE
            else -> WebMedia.kindOf(url)
        }
        if (kind == null) { toast("Zoomplay ne télécharge que les vidéos, les sons et les images"); return }
        val name = URLUtil.guessFileName(url, disposition, mime).substringBeforeLast('.')
        take(WebMedia(url, kind, pageUrl, agent, name))
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun menu(anchor: View) {
        val p = PopupMenu(this, anchor)
        p.menu.add(0, 1, 0, "Accueil du navigateur")
        p.menu.add(0, 2, 1, "Effacer mes traces de navigation")
        p.setOnMenuItemClickListener {
            if (it.itemId == 1) showHome() else {
                CookieManager.getInstance().removeAllCookies(null)
                WebStorage.getInstance().deleteAllData()
                web.clearCache(true)
                showHome()
                toast("Traces effacées")
            }
            true
        }
        p.show()
    }
}
