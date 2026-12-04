package fr.matheo.mangatranslator

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ProgressBar

/**
 * Étape 1 : un navigateur minimal (barre d'adresse + WebView).
 * Pas de moteur de recherche : ce qu'on tape est toujours traité comme une adresse.
 */
class MainActivity : Activity() {

    private lateinit var page: WebView
    private lateinit var adresse: EditText
    private lateinit var progression: ProgressBar

    private val prefs by lazy { getSharedPreferences("navigation", MODE_PRIVATE) }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        page = findViewById(R.id.page)
        adresse = findViewById(R.id.adresse)
        progression = findViewById(R.id.progression)

        page.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true // zoom à deux doigts
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // Pas de nouvelles fenêtres : les liens target=_blank s'ouvrent ici,
            // et les pop-ups publicitaires ouverts par script sont ignorés.
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(page, true)

        page.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val schema = req.url.scheme?.lowercase()
                // On reste dans l'app pour http(s) ; le reste (intent:, market:,
                // liens d'applis publicitaires…) est simplement bloqué.
                return schema != "http" && schema != "https"
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (!adresse.hasFocus()) adresse.setText(url)
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (!adresse.hasFocus()) adresse.setText(url)
                prefs.edit().putString("derniere", url).apply()
            }
        }

        page.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, pourcent: Int) {
                progression.progress = pourcent
                progression.visibility = if (pourcent < 100) View.VISIBLE else View.GONE
            }
        }

        adresse.setOnEditorActionListener { _, action, event ->
            val entree = action == EditorInfo.IME_ACTION_GO ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (entree) ouvrir(adresse.text.toString())
            entree
        }

        findViewById<ImageButton>(R.id.recharger).setOnClickListener { page.reload() }

        when {
            savedInstanceState != null -> page.restoreState(savedInstanceState)
            lienRecu(intent) != null -> ouvrir(lienRecu(intent)!!)
            else -> prefs.getString("derniere", null)?.let { page.loadUrl(it) }
                ?: adresse.requestFocus()
        }
    }

    /** Transforme ce qui a été tapé en adresse : ajoute https:// si besoin. */
    private fun ouvrir(texte: String) {
        val brut = texte.trim()
        if (brut.isEmpty()) return
        val url = if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(brut)) brut else "https://$brut"
        page.loadUrl(url)
        adresse.clearFocus()
        page.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(adresse.windowToken, 0)
    }

    /** Lien partagé depuis une autre app (« Partager » → MangaTranslator). */
    private fun lienRecu(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_SEND) return null
        val texte = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return null
        return Regex("https?://\\S+").find(texte)?.value
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        lienRecu(intent)?.let { ouvrir(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        page.saveState(outState)
    }

    @Deprecated("Remplacé par OnBackInvokedCallback, mais suffisant ici")
    override fun onBackPressed() {
        if (page.canGoBack()) page.goBack() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun onPause() {
        super.onPause()
        page.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onResume() {
        super.onResume()
        page.onResume()
    }

    override fun onDestroy() {
        page.destroy()
        super.onDestroy()
    }
}
