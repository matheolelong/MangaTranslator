package fr.matheo.mangatranslator

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.HttpResponseCache
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.Toast
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Un navigateur minimal (barre d'adresse + WebView) dans lequel le code de
 * l'extension est injecté. Pas de moteur de recherche : ce qu'on tape est
 * toujours traité comme une adresse.
 */
class MainActivity : Activity() {

    private lateinit var page: WebView
    private lateinit var adresse: EditText
    private lateinit var progression: ProgressBar

    private val prefs by lazy { getSharedPreferences("navigation", MODE_PRIVATE) }
    private lateinit var stockage: Stockage
    private lateinit var pont: Pont
    private lateinit var traduction: Traduction
    private val erreursMontrees = HashSet<String>()
    private lateinit var basculer: ImageButton
    private var traductionsVisibles = true
    private lateinit var bloqueur: BloqueurPubs
    private lateinit var barre: View
    private lateinit var boutonFavoris: ImageButton
    private var pleinEcran = false

    /** Réglages au moment d'ouvrir l'écran de réglages : comparés au retour. */
    private var avantReglages: Map<String, Any>? = null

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
        // Pour déboguer depuis le PC : chrome://inspect (téléphone branché en USB)
        WebView.setWebContentsDebuggingEnabled(true)
        // Cache HTTP des images téléchargées pour l'OCR (comme cache: "force-cache")
        if (HttpResponseCache.getInstalled() == null) {
            HttpResponseCache.install(File(cacheDir, "images"), 100L * 1024 * 1024)
        }

        stockage = Stockage.get(this)
        traduction = Traduction()
        pont = Pont(stockage, MoteurOcr(stockage, page.settings.userAgentString), traduction, ::montrerErreur)
        brancherExtension()
        bloqueur = BloqueurPubs(this)
        bloqueur.actif = stockage.bloquerPubs

        page.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val schema = req.url.scheme?.lowercase()
                // On reste dans l'app pour http(s) ; le reste (intent:, market:,
                // liens d'applis publicitaires…) est simplement bloqué.
                if (schema != "http" && schema != "https") return true
                // Redirection de toute la page vers une pub
                if (bloqueur.bloque(req.url.host)) {
                    Toast.makeText(this@MainActivity, "Pub bloquée : ${req.url.host}", Toast.LENGTH_SHORT).show()
                    return true
                }
                return false
            }

            // Scripts, images, cadres publicitaires de la page (appelé hors du fil principal)
            override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                if (req.isForMainFrame || !bloqueur.bloque(req.url.host)) return null
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (!adresse.hasFocus()) adresse.setText(url)
                pont.urlPage = url
                erreursMontrees.clear()
                traductionsVisibles = true // content.js repart à zéro sur chaque page
                majBasculer()
            }

            // Changement d'adresse sans rechargement (sites en JavaScript, history.pushState)
            override fun doUpdateVisitedHistory(view: WebView, url: String, recharge: Boolean) {
                if (!adresse.hasFocus()) adresse.setText(url)
                pont.urlPage = url
                majBasculer()
                majFavoris()
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (!adresse.hasFocus()) adresse.setText(url)
                majFavoris()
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
        barre = findViewById(R.id.barre)
        boutonFavoris = findViewById(R.id.favoris)
        boutonFavoris.setOnClickListener { montrerFavoris() }
        findViewById<ImageButton>(R.id.plein_ecran).setOnClickListener { changerPleinEcran(true) }
        findViewById<ImageButton>(R.id.reglages).setOnClickListener { ouvrirReglages() }
        basculer = findViewById(R.id.basculer)
        basculer.setOnClickListener {
            traductionsVisibles = !traductionsVisibles
            pont.envoyerMessage(JSONObject().put("type", "basculer"))
            majBasculer()
        }

        when {
            savedInstanceState != null -> page.restoreState(savedInstanceState)
            lienRecu(intent) != null -> ouvrir(lienRecu(intent)!!)
            else -> prefs.getString("derniere", null)?.let { page.loadUrl(it) }
                ?: if (lireFavoris().isNotEmpty()) montrerFavoris() else adresse.requestFocus()
        }
    }

    // ------------------------------------------------------------------ favoris

    /** Favoris : [{ "titre": …, "url": … }] dans les préférences. */
    private fun lireFavoris(): List<Pair<String, String>> {
        val a = try {
            JSONArray(prefs.getString("favoris", "[]"))
        } catch (e: Exception) {
            JSONArray()
        }
        return (0 until a.length()).mapNotNull { i ->
            a.optJSONObject(i)?.let { it.optString("titre") to it.optString("url") }
        }
    }

    private fun ecrireFavoris(liste: List<Pair<String, String>>) {
        val a = JSONArray()
        for ((titre, url) in liste) a.put(JSONObject().put("titre", titre).put("url", url))
        prefs.edit().putString("favoris", a.toString()).apply()
        majFavoris()
    }

    /** Étoile pleine si la page affichée est dans les favoris. */
    private fun majFavoris() {
        val url = page.url
        val present = url != null && lireFavoris().any { it.second == url }
        boutonFavoris.setImageResource(if (present) R.drawable.etoile_pleine else R.drawable.etoile_vide)
    }

    private fun montrerFavoris() {
        val favoris = lireFavoris()
        val url = page.url?.takeIf { it.startsWith("http") }
        val present = url != null && favoris.any { it.second == url }
        val boite = AlertDialog.Builder(this).setTitle("Favoris")
        if (favoris.isEmpty()) boite.setMessage("Aucun favori pour l'instant.")
        else boite.setItems(favoris.map { it.first }.toTypedArray()) { _, i -> ouvrir(favoris[i].second) }
        if (url != null) {
            if (present) {
                boite.setPositiveButton("Retirer cette page") { _, _ -> ecrireFavoris(favoris.filter { it.second != url }) }
            } else {
                boite.setPositiveButton("Ajouter cette page") { _, _ ->
                    val titre = page.title?.takeIf { it.isNotBlank() } ?: Uri.parse(url).host ?: url
                    ecrireFavoris(favoris + (titre to url))
                    Toast.makeText(this, "Ajouté aux favoris", Toast.LENGTH_SHORT).show()
                }
            }
        }
        if (favoris.isNotEmpty()) boite.setNeutralButton("Supprimer…") { _, _ -> supprimerFavoris() }
        boite.setNegativeButton("Fermer", null).show()
    }

    private fun supprimerFavoris() {
        val favoris = lireFavoris()
        val coches = BooleanArray(favoris.size)
        AlertDialog.Builder(this)
            .setTitle("Supprimer des favoris")
            .setMultiChoiceItems(favoris.map { it.first }.toTypedArray(), coches) { _, i, oui -> coches[i] = oui }
            .setPositiveButton("Supprimer") { _, _ -> ecrireFavoris(favoris.filterIndexed { i, _ -> !coches[i] }) }
            .setNegativeButton("Annuler", null)
            .show()
    }

    // -------------------------------------------------------------- plein écran

    /** Cache la barre d'adresse et les barres d'Android ; le bouton Retour en sort. */
    private fun changerPleinEcran(actif: Boolean) {
        pleinEcran = actif
        barre.visibility = if (actif) View.GONE else View.VISIBLE
        if (Build.VERSION.SDK_INT >= 30) {
            val controle = window.insetsController ?: return
            if (actif) {
                controle.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controle.hide(WindowInsets.Type.systemBars())
            } else {
                controle.show(WindowInsets.Type.systemBars())
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (actif) {
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            } else {
                View.SYSTEM_UI_FLAG_VISIBLE
            }
        }
        if (actif) Toast.makeText(this, "Plein écran : Retour pour en sortir", Toast.LENGTH_SHORT).show()
    }

    /**
     * Injecte pont.js + commun.js + content.js (+ content.css) au début de chaque page,
     * lancés une fois le DOM prêt, comme le content script de l'extension.
     */
    private fun brancherExtension() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        ) {
            Toast.makeText(this, "WebView trop ancienne : mets à jour « Android System WebView »", Toast.LENGTH_LONG).show()
            return
        }
        fun asset(nom: String) = assets.open(nom).bufferedReader().use { it.readText() }
        val css = JSONObject.quote(asset("extension/content.css"))
        // Comic Neue (libre, proche de Comic Sans MS) : chargée depuis l'app, pas depuis le réseau
        val policeBD = assets.open(Stockage.FICHIER_COMIC).use { Base64.encodeToString(it.readBytes(), Base64.NO_WRAP) }
        val script = """
(() => {
  if (window.top !== window || window.__mtInjecte || !window.mtPont) return;
  window.__mtInjecte = true;
  const pont = window.mtPont; // gardé tout de suite, avant que la page puisse y toucher
${asset("pont.js")}
  const chrome = mtCreerChrome(pont);
  const lancer = async () => {
    try {
      // Police ajoutée à partir d'octets : pas de téléchargement, pas bloquée par la CSP du site
      const octets = Uint8Array.from(atob("$policeBD"), (c) => c.charCodeAt(0));
      const face = new FontFace("${Stockage.POLICE_COMIC}", octets.buffer);
      document.fonts.add(face);
      await face.load(); // avant de mesurer la taille du texte des bulles
    } catch (e) {
      console.error("[MangaTranslator] police :", e);
    }
    try {
      // Feuille construite : pas bloquée par la Content-Security-Policy du site
      const feuille = new CSSStyleSheet();
      feuille.replaceSync($css);
      document.adoptedStyleSheets = [...document.adoptedStyleSheets, feuille];
    } catch (e) {
      console.error("[MangaTranslator] CSS :", e);
    }
    // Pas d'API Translator dans la WebView : content.js reçoit celle de pont.js (ML Kit)
    const Translator = window.Translator || mtCreerTranslator(chrome);
    (function (chrome, Translator, self) {
${asset("extension/commun.js")}
${asset("extension/content.js")}
    })(chrome, Translator, { Translator });
  };
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", lancer, { once: true });
  else lancer();
})();
"""
        WebViewCompat.addWebMessageListener(page, "mtPont", setOf("*"), pont)
        WebViewCompat.addDocumentStartJavaScript(page, script, setOf("*"))
    }

    /** Erreur d'OCR : affichée une fois par page (sur mobile, pas d'infobulle sur les pastilles). */
    private fun montrerErreur(texte: String) {
        if (erreursMontrees.add(texte)) Toast.makeText(this, "MangaTranslator : $texte", Toast.LENGTH_LONG).show()
    }

    private fun domaineActuel() = Stockage.domaine(Uri.parse(pont.urlPage).host)

    /** Bouton flottant : seulement sur les sites activés ; atténué quand les traductions sont cachées. */
    private fun majBasculer() {
        basculer.visibility = if (stockage.siteActif(domaineActuel())) View.VISIBLE else View.GONE
        basculer.alpha = if (traductionsVisibles) 1f else 0.45f
    }

    private fun reglagesPourPage(): Map<String, Any> = mapOf(
        "sites" to stockage.sites,
        "moteur" to stockage.moteur,
        "police" to stockage.police,
    )

    private fun ouvrirReglages() {
        avantReglages = reglagesPourPage()
        startActivity(Intent(this, ReglagesActivity::class.java).putExtra(ReglagesActivity.EXTRA_DOMAINE, domaineActuel()))
    }

    /** Retour de l'écran de réglages : on prévient la page de ce qui a changé (chrome.storage.onChanged). */
    private fun transmettreReglages() {
        val avant = avantReglages ?: return
        avantReglages = null
        for ((cle, valeur) in reglagesPourPage()) {
            if (avant[cle] == valeur) continue
            pont.signalerChangement(cle, if (valeur is List<*>) JSONArray(valeur) else valeur)
        }
        majBasculer()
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
        if (pleinEcran) changerPleinEcran(false)
        else if (page.canGoBack()) page.goBack() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun onPause() {
        super.onPause()
        page.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onResume() {
        super.onResume()
        page.onResume()
        bloqueur.actif = stockage.bloquerPubs
        transmettreReglages()
    }

    override fun onDestroy() {
        page.destroy()
        traduction.fermer()
        super.onDestroy()
    }
}
