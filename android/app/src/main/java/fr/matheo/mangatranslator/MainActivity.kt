package fr.matheo.mangatranslator

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.http.HttpResponseCache
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Calendar
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Deux écrans dans la même activité : l'accueil (favoris, reprendre la lecture,
 * récemment ouverts) et la lecture (WebView dans laquelle le code de l'extension
 * est injecté). La WebView reste chargée quand on revient à l'accueil.
 */
class MainActivity : AppCompatActivity() {

    // Lecture
    private lateinit var ecranLecture: View
    private lateinit var page: WebView
    private lateinit var barre: View
    private lateinit var pilule: View
    private lateinit var piluleSite: TextView
    private lateinit var piluleTitre: TextView
    private lateinit var adresse: EditText
    private lateinit var boutonFavori: ImageButton
    private lateinit var progression: LinearProgressIndicator
    private lateinit var puceEtat: TextView
    private lateinit var basculer: FloatingActionButton
    private lateinit var boutonsFlottants: View

    // Accueil
    private lateinit var ecranAccueil: View
    private lateinit var adresseAccueil: EditText

    private lateinit var stockage: Stockage
    private lateinit var bibliotheque: Bibliotheque
    private lateinit var pont: Pont
    private lateinit var traduction: Traduction
    private lateinit var bloqueur: BloqueurPubs

    private val principal = Handler(Looper.getMainLooper())
    private val erreursMontrees = HashSet<String>()
    private var traductionsVisibles = true
    private var pleinEcran = false
    private var enChargement = false
    private var hautSysteme = 0
    private var basSysteme = 0

    /** Réglages au moment d'ouvrir l'écran de réglages : comparés au retour. */
    private var avantReglages: Map<String, Any>? = null

    private val dp get() = resources.displayMetrics.density

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false) // on dessine sous les barres d'Android
        setContentView(R.layout.activity_main)

        ecranLecture = findViewById(R.id.ecran_lecture)
        page = findViewById(R.id.page)
        barre = findViewById(R.id.barre)
        pilule = findViewById(R.id.pilule)
        piluleSite = findViewById(R.id.pilule_site)
        piluleTitre = findViewById(R.id.pilule_titre)
        adresse = findViewById(R.id.adresse)
        boutonFavori = findViewById(R.id.favoris)
        progression = findViewById(R.id.progression)
        puceEtat = findViewById(R.id.puce_etat)
        basculer = findViewById(R.id.basculer)
        boutonsFlottants = findViewById(R.id.boutons_flottants)
        ecranAccueil = findViewById(R.id.ecran_accueil)
        adresseAccueil = findViewById(R.id.adresse_accueil)

        stockage = Stockage.get(this)
        bibliotheque = Bibliotheque(this)
        traduction = Traduction()
        bloqueur = BloqueurPubs(this)
        bloqueur.actif = stockage.bloquerPubs

        gererBarresSysteme()
        preparerPage()
        pont = Pont(
            stockage, MoteurOcr(stockage, page.settings.userAgentString), traduction,
            ::montrerErreur, ::majActivite,
        )
        brancherExtension()
        preparerLecture()
        preparerAccueil()
        onBackPressedDispatcher.addCallback(this, retour)

        val lien = lienRecu(intent)
        when {
            lien != null -> ouvrir(lien)
            savedInstanceState != null && savedInstanceState.getBoolean("lecture") -> {
                page.restoreState(savedInstanceState)
                montrerLecture()
            }
            else -> montrerAccueil()
        }
    }

    // ===================================================================== écrans

    private fun montrerAccueil() {
        if (ecranLecture.visibility == View.VISIBLE) capturerApercu()
        changerPleinEcran(false)
        ecranLecture.visibility = View.GONE
        ecranAccueil.visibility = View.VISIBLE
        remplirAccueil()
    }

    private fun montrerLecture() {
        ecranAccueil.visibility = View.GONE
        ecranLecture.visibility = View.VISIBLE
        cacherClavier()
    }

    private val lectureAffichee get() = ecranLecture.visibility == View.VISIBLE

    /** Retour : plein écran → adresse en cours de saisie → page précédente → accueil → quitter. */
    private val retour = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            when {
                pleinEcran -> changerPleinEcran(false)
                lectureAffichee && adresse.visibility == View.VISIBLE -> fermerSaisieAdresse()
                lectureAffichee && page.canGoBack() -> page.goBack()
                lectureAffichee -> montrerAccueil()
                else -> {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        }
    }

    /** Marges pour les barres d'Android (l'app dessine dessous). */
    private fun gererBarresSysteme() {
        val contenuAccueil = findViewById<View>(R.id.contenu_accueil)
        val navBas = findViewById<View>(R.id.nav_bas)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content)) { _, insets ->
            val barres = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            hautSysteme = barres.top
            basSysteme = barres.bottom
            barre.updatePadding(top = (6 * dp).roundToInt() + barres.top)
            contenuAccueil.updatePadding(top = (16 * dp).roundToInt() + barres.top)
            navBas.updatePadding(bottom = (10 * dp).roundToInt() + barres.bottom)
            if (!pleinEcran) ecranLecture.updatePadding(bottom = barres.bottom)
            insets
        }
    }

    // ===================================================================== lecture

    @SuppressLint("SetJavaScriptEnabled")
    private fun preparerPage() {
        page.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true // zoom à deux doigts
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // Nouvelles fenêtres interceptées par onCreateWindow : un lien du même site
            // s'ouvre ici, une pub (autre site) est bloquée. Sans cela, Android
            // chargerait la pub à la place de la page.
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(page, true)
        // Pour déboguer depuis le PC : chrome://inspect (téléphone branché en USB)
        WebView.setWebContentsDebuggingEnabled(true)
        // Cache HTTP des images téléchargées pour l'OCR (comme cache: "force-cache")
        if (HttpResponseCache.getInstalled() == null) {
            HttpResponseCache.install(File(cacheDir, "images"), 100L * 1024 * 1024)
        }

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
                pont.urlPage = url
                pont.nouvellePage()
                erreursMontrees.clear()
                traductionsVisibles = true // content.js repart à zéro sur chaque page
                enChargement = true
                majBarre()
            }

            // Changement d'adresse sans rechargement (sites en JavaScript, history.pushState)
            override fun doUpdateVisitedHistory(view: WebView, url: String, recharge: Boolean) {
                pont.urlPage = url
                majBarre()
            }

            override fun onPageFinished(view: WebView, url: String) {
                enChargement = false
                majBarre()
                if (url.startsWith("http")) {
                    bibliotheque.noter(view.title?.takeIf { it.isNotBlank() } ?: Stockage.domaine(Uri.parse(url).host), url)
                    // Aperçu pour l'accueil, une fois les images affichées
                    principal.postDelayed({ if (page.url == url && lectureAffichee) capturerApercu() }, 2500)
                }
            }
        }

        page.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, pourcent: Int) {
                if (enChargement) progression.setProgressCompat(pourcent, true)
            }

            override fun onReceivedTitle(view: WebView, titre: String?) = majBarre()

            override fun onCreateWindow(view: WebView, dialogue: Boolean, geste: Boolean, message: android.os.Message): Boolean {
                // Fenêtre jetable : elle sert seulement à connaître l'adresse demandée
                val temp = WebView(this@MainActivity)
                var traite = false
                fun decider(url: Uri) {
                    if (traite) return
                    traite = true
                    principal.post { temp.destroy() }
                    nouvelleFenetre(url)
                }
                temp.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                        decider(req.url)
                        return true
                    }

                    override fun onPageStarted(v: WebView, url: String, favicon: Bitmap?) {
                        v.stopLoading()
                        decider(Uri.parse(url))
                    }
                }
                (message.obj as WebView.WebViewTransport).webView = temp
                message.sendToTarget()
                return true
            }
        }

        // Après le chargement, la barre montre l'avancement dans la page
        page.setOnScrollChangeListener { _, _, y, _, _ ->
            if (enChargement) return@setOnScrollChangeListener
            val total = page.contentHeight * page.scale - page.height
            progression.setProgressCompat(if (total > 0) (100 * y / total).roundToInt().coerceIn(0, 100) else 0, false)
        }
    }

    private fun preparerLecture() {
        findViewById<View>(R.id.vers_accueil).setOnClickListener { montrerAccueil() }
        pilule.setOnClickListener { ouvrirSaisieAdresse() }
        adresse.setOnEditorActionListener { _, action, event ->
            val entree = action == EditorInfo.IME_ACTION_GO ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (entree) ouvrir(adresse.text.toString())
            entree
        }
        adresse.setOnFocusChangeListener { _, focus -> if (!focus) fermerSaisieAdresse() }

        boutonFavori.setOnClickListener {
            val url = page.url?.takeIf { it.startsWith("http") } ?: return@setOnClickListener
            val ajoute = bibliotheque.basculerFavori(page.title?.takeIf { it.isNotBlank() } ?: Stockage.domaine(Uri.parse(url).host), url)
            majBarre()
            Snackbar.make(ecranLecture, if (ajoute) "Ajouté aux favoris" else "Retiré des favoris", Snackbar.LENGTH_SHORT)
                .setAnchorView(boutonsFlottants).show()
        }

        findViewById<View>(R.id.menu).setOnClickListener { v ->
            PopupMenu(this, v).apply {
                menu.add(0, 1, 0, "Recharger")
                menu.add(0, 2, 1, "Partager le lien")
                menu.add(0, 3, 2, "Favoris")
                menu.add(0, 4, 3, "Réglages")
                setOnMenuItemClickListener {
                    when (it.itemId) {
                        1 -> page.reload()
                        2 -> partager()
                        3 -> montrerFavoris()
                        4 -> ouvrirReglages()
                    }
                    true
                }
            }.show()
        }

        findViewById<View>(R.id.plein_ecran).setOnClickListener { changerPleinEcran(!pleinEcran) }
        basculer.setOnClickListener {
            traductionsVisibles = !traductionsVisibles
            pont.envoyerMessage(JSONObject().put("type", "basculer"))
            majBarre()
        }
    }

    /** Pilule d'adresse, étoile, bouton des traductions : d'après la page affichée. */
    private fun majBarre() {
        val url = page.url ?: pont.urlPage
        val site = Stockage.domaine(Uri.parse(url).host)
        piluleSite.text = site.ifEmpty { "Nouvelle page" }
        piluleTitre.text = page.title?.takeIf { it.isNotBlank() && it != url } ?: url
        boutonFavori.setImageResource(if (bibliotheque.estFavori(page.url)) R.drawable.ic_etoile_pleine else R.drawable.ic_etoile)
        basculer.visibility = if (stockage.siteActif(site)) View.VISIBLE else View.GONE
        basculer.setImageResource(if (traductionsVisibles) R.drawable.ic_oeil else R.drawable.ic_oeil_barre)
        basculer.contentDescription = if (traductionsVisibles) "Cacher les traductions" else "Montrer les traductions"
    }

    private fun ouvrirSaisieAdresse() {
        pilule.visibility = View.INVISIBLE
        adresse.visibility = View.VISIBLE
        adresse.setText(page.url ?: "")
        adresse.requestFocus()
        adresse.selectAll()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(adresse, 0)
    }

    private fun fermerSaisieAdresse() {
        if (adresse.visibility != View.VISIBLE) return
        adresse.visibility = View.GONE
        pilule.visibility = View.VISIBLE
        cacherClavier()
    }

    /** « Traduction DeepL · 8 / 12 images », caché 2,5 s après la dernière image. */
    private fun majActivite(traitees: Int, demandees: Int) {
        principal.removeCallbacks(cacherPuce)
        if (demandees == 0) {
            puceEtat.visibility = View.GONE
            return
        }
        val moteur = if (stockage.moteur == "deepl") "DeepL" else "Google"
        puceEtat.visibility = View.VISIBLE
        if (traitees < demandees) {
            puceEtat.text = "Traduction $moteur · $traitees / $demandees images"
            puceEtat.setCompoundDrawablesRelativeWithIntrinsicBounds(point(R.color.ambre), null, null, null)
        } else {
            puceEtat.text = "Traduit · $demandees image${if (demandees > 1) "s" else ""}"
            puceEtat.setCompoundDrawablesRelativeWithIntrinsicBounds(point(R.color.vert_texte), null, null, null)
            principal.postDelayed(cacherPuce, 2500)
        }
    }

    private val cacherPuce = Runnable { puceEtat.visibility = View.GONE }

    private fun point(couleur: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(ContextCompat.getColor(this@MainActivity, couleur))
        setSize((8 * dp).roundToInt(), (8 * dp).roundToInt())
    }

    /** Petite capture de la page pour l'accueil. */
    private fun capturerApercu() {
        val url = page.url?.takeIf { it.startsWith("http") } ?: return
        if (page.width == 0 || page.height == 0) return
        try {
            val largeur = 270
            val hauteurSource = min(page.height, page.width * 4 / 3)
            val echelle = largeur.toFloat() / page.width
            val image = Bitmap.createBitmap(largeur, (hauteurSource * echelle).roundToInt(), Bitmap.Config.ARGB_8888)
            Canvas(image).apply {
                scale(echelle, echelle)
                translate(-page.scrollX.toFloat(), -page.scrollY.toFloat())
                page.draw(this)
            }
            Thread { bibliotheque.garderApercu(url, image) }.start()
        } catch (e: Exception) {
            // Pas d'aperçu : l'accueil montrera l'initiale du site
        }
    }

    /** Lien ouvert « dans une nouvelle fenêtre » : même site → ici ; sinon bloqué (pub probable). */
    private fun nouvelleFenetre(url: Uri) {
        val schema = url.scheme?.lowercase()
        if (schema != "http" && schema != "https") return
        val hote = url.host ?: return
        when {
            bloqueur.bloque(hote) -> Snackbar.make(ecranLecture, "Pub bloquée : $hote", Snackbar.LENGTH_SHORT)
                .setAnchorView(boutonsFlottants).show()
            bloqueur.memeSite(hote, Uri.parse(page.url ?: "").host) -> page.loadUrl(url.toString())
            else -> Snackbar.make(ecranLecture, "Fenêtre bloquée : $hote", Snackbar.LENGTH_LONG)
                .setAction("Ouvrir") { page.loadUrl(url.toString()) }
                .setAnchorView(boutonsFlottants).show()
        }
    }

    private fun partager() {
        val url = page.url ?: return
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), null))
    }

    // ================================================================= plein écran

    /** Cache la barre du haut et les barres d'Android ; le bouton Retour en sort. */
    private fun changerPleinEcran(actif: Boolean) {
        if (pleinEcran == actif) return
        pleinEcran = actif
        barre.visibility = if (actif) View.GONE else View.VISIBLE
        progression.visibility = if (actif) View.GONE else View.VISIBLE
        ecranLecture.updatePadding(bottom = if (actif) 0 else basSysteme)
        val controle = WindowInsetsControllerCompat(window, window.decorView)
        if (actif) {
            controle.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controle.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controle.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // ===================================================================== accueil

    private fun preparerAccueil() {
        findViewById<View>(R.id.reglages_accueil).setOnClickListener { ouvrirReglages() }
        adresseAccueil.setOnEditorActionListener { _, action, event ->
            val entree = action == EditorInfo.IME_ACTION_GO ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (entree) {
                ouvrir(adresseAccueil.text.toString())
                adresseAccueil.text.clear()
            }
            entree
        }
        findViewById<View>(R.id.nav_accueil).setOnClickListener {
            findViewById<NestedScrollView>(R.id.defilement_accueil).smoothScrollTo(0, 0)
        }
        findViewById<View>(R.id.nav_lecture).setOnClickListener {
            when {
                page.url != null -> montrerLecture()
                bibliotheque.historique().isNotEmpty() -> ouvrir(bibliotheque.historique().first().url)
                else -> Toast.makeText(this, "Aucune page ouverte pour l'instant", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<View>(R.id.nav_favoris).setOnClickListener { montrerFavoris() }
        // Icônes de la barre du bas : blanc = onglet actif, gris sinon
        for ((id, actif) in listOf(R.id.nav_accueil to true, R.id.nav_lecture to false, R.id.nav_favoris to false)) {
            findViewById<TextView>(id).compoundDrawableTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, if (actif) R.color.texte else R.color.texte_doux))
        }
    }

    private fun remplirAccueil() {
        val heure = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        findViewById<TextView>(R.id.salutation).text = when (heure) {
            in 5..11 -> "Bonjour"
            in 12..17 -> "Bon après-midi"
            else -> "Bonsoir"
        }
        val favoris = bibliotheque.favoris()
        val historique = bibliotheque.historique()

        // Tuiles des favoris : 2 par ligne, 6 au plus (la 6e ouvre la liste complète s'il y en a plus)
        val grille = findViewById<LinearLayout>(R.id.grille_favoris)
        grille.removeAllViews()
        val tuiles = if (favoris.size > 6) favoris.take(5) else favoris
        val elements: List<Pair<String, () -> Unit>> = tuiles.map { f -> f.titre to { ouvrir(f.url) } } +
            if (favoris.size > 6) listOf("Tous les favoris (${favoris.size})" to { montrerFavoris() }) else emptyList()
        grille.visibility = if (elements.isEmpty()) View.GONE else View.VISIBLE
        for (ligne in elements.chunked(2)) {
            val rangee = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                if (grille.childCount > 0) setPadding(0, (8 * dp).roundToInt(), 0, 0)
            }
            ligne.forEachIndexed { i, (titre, action) ->
                val tuile = LayoutInflater.from(this).inflate(R.layout.item_tuile, rangee, false)
                tuile.findViewById<TextView>(R.id.initiale).apply {
                    text = if (titre.startsWith("Tous les favoris")) "★" else Bibliotheque.initiale(titre)
                    setBackgroundColor(Bibliotheque.couleur(titre))
                }
                tuile.findViewById<TextView>(R.id.nom).text = titre
                tuile.setOnClickListener { action() }
                tuile.clipToOutline = true // coins arrondis (l'attribut XML n'existe qu'à partir d'Android 12)
                if (i == 1) tuile.updateLayoutParams<LinearLayout.LayoutParams> { marginStart = (8 * dp).roundToInt() }
                rangee.addView(tuile)
            }
            if (ligne.size == 1) rangee.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = (8 * dp).roundToInt() })
            grille.addView(rangee)
        }

        // Reprendre la lecture : dernière page ouverte
        val carte = findViewById<ViewGroup>(R.id.carte_reprendre)
        carte.removeAllViews()
        val derniere = historique.firstOrNull()
        val avecReprise = derniere != null
        findViewById<View>(R.id.titre_reprendre).visibility = if (avecReprise) View.VISIBLE else View.GONE
        carte.visibility = if (avecReprise) View.VISIBLE else View.GONE
        if (derniere != null) {
            val v = LayoutInflater.from(this).inflate(R.layout.item_reprendre, carte, false)
            remplirVignette(v, derniere)
            v.findViewById<TextView>(R.id.site).text = derniere.site
            v.findViewById<TextView>(R.id.titre).text = derniere.titre
            v.findViewById<TextView>(R.id.quand).text = "Ouvert " + Bibliotheque.ilYa(derniere.quand)
            v.setOnClickListener { if (page.url == derniere.url) montrerLecture() else ouvrir(derniere.url) }
            carte.addView(v)
        }

        // Récemment ouverts
        val recents = historique.drop(1).take(10)
        val liste = findViewById<LinearLayout>(R.id.liste_recents)
        liste.removeAllViews()
        findViewById<View>(R.id.titre_recents).visibility = if (recents.isEmpty()) View.GONE else View.VISIBLE
        (liste.parent as View).visibility = if (recents.isEmpty()) View.GONE else View.VISIBLE
        for (e in recents) {
            val v = LayoutInflater.from(this).inflate(R.layout.item_recent, liste, false)
            remplirVignette(v, e)
            v.findViewById<TextView>(R.id.titre).text = e.titre
            v.findViewById<TextView>(R.id.site).text = e.site
            v.setOnClickListener { ouvrir(e.url) }
            liste.addView(v)
        }

        findViewById<View>(R.id.accueil_vide).visibility =
            if (favoris.isEmpty() && historique.isEmpty()) View.VISIBLE else View.GONE
    }

    /** Aperçu de la page s'il existe, sinon l'initiale du site sur sa couleur. */
    private fun remplirVignette(v: View, e: Entree) {
        v.findViewById<TextView>(R.id.initiale).apply {
            text = Bibliotheque.initiale(e.site.ifEmpty { e.titre })
            setBackgroundColor(Bibliotheque.couleur(e.site))
        }
        val image = v.findViewById<ImageView>(R.id.apercu)
        (image.parent as View).clipToOutline = true
        image.setImageBitmap(null)
        Thread {
            val bmp = bibliotheque.apercu(e.url)
            if (bmp != null) principal.post { image.setImageBitmap(bmp) }
        }.start()
    }

    // ==================================================================== favoris

    private fun montrerFavoris() {
        val feuille = BottomSheetDialog(this)
        val vue = LayoutInflater.from(this).inflate(R.layout.feuille_favoris, null)
        val liste = vue.findViewById<LinearLayout>(R.id.liste)
        val ajouter = vue.findViewById<MaterialButton>(R.id.ajouter_page)
        val vide = vue.findViewById<View>(R.id.vide)

        fun remplir() {
            val favoris = bibliotheque.favoris()
            liste.removeAllViews()
            vide.visibility = if (favoris.isEmpty()) View.VISIBLE else View.GONE
            val url = page.url?.takeIf { it.startsWith("http") }
            ajouter.visibility = if (url != null && !bibliotheque.estFavori(url)) View.VISIBLE else View.GONE
            for (f in favoris) {
                val ligne = LayoutInflater.from(this).inflate(R.layout.ligne_favori, liste, false)
                ligne.findViewById<TextView>(R.id.initiale).apply {
                    text = Bibliotheque.initiale(f.titre)
                    background.mutate().setTint(Bibliotheque.couleur(f.titre))
                }
                ligne.findViewById<TextView>(R.id.titre).text = f.titre
                ligne.findViewById<TextView>(R.id.site).text = f.site
                ligne.setOnClickListener {
                    feuille.dismiss()
                    ouvrir(f.url)
                }
                ligne.findViewById<View>(R.id.supprimer).setOnClickListener {
                    bibliotheque.retirerFavori(f.url)
                    remplir()
                    majBarre()
                    if (!lectureAffichee) remplirAccueil()
                }
                liste.addView(ligne)
            }
        }

        ajouter.setOnClickListener {
            val url = page.url ?: return@setOnClickListener
            bibliotheque.basculerFavori(page.title?.takeIf { it.isNotBlank() } ?: Stockage.domaine(Uri.parse(url).host), url)
            remplir()
            majBarre()
            if (!lectureAffichee) remplirAccueil()
        }
        remplir()
        feuille.setContentView(vue)
        feuille.show()
    }

    // ============================================================ extension / pont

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
        if (!erreursMontrees.add(texte)) return
        Snackbar.make(ecranLecture, texte, Snackbar.LENGTH_LONG).setAnchorView(boutonsFlottants).show()
    }

    private fun domaineActuel() = Stockage.domaine(Uri.parse(page.url ?: pont.urlPage).host)

    private fun reglagesPourPage(): Map<String, Any> = mapOf(
        "sites" to stockage.sites,
        "moteur" to stockage.moteur,
        "police" to stockage.police,
    )

    private fun ouvrirReglages() {
        avantReglages = reglagesPourPage()
        val domaine = if (lectureAffichee || page.url != null) domaineActuel() else ""
        startActivity(Intent(this, ReglagesActivity::class.java).putExtra(ReglagesActivity.EXTRA_DOMAINE, domaine))
    }

    /** Retour de l'écran de réglages : on prévient la page de ce qui a changé (chrome.storage.onChanged). */
    private fun transmettreReglages() {
        val avant = avantReglages ?: return
        avantReglages = null
        for ((cle, valeur) in reglagesPourPage()) {
            if (avant[cle] == valeur) continue
            pont.signalerChangement(cle, if (valeur is List<*>) JSONArray(valeur) else valeur)
        }
        majBarre()
    }

    // ================================================================= navigation

    /** Transforme ce qui a été tapé en adresse (ajoute https:// si besoin) et l'ouvre en lecture. */
    private fun ouvrir(texte: String) {
        val brut = texte.trim()
        if (brut.isEmpty()) return
        val url = if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(brut)) brut else "https://$brut"
        page.loadUrl(url)
        fermerSaisieAdresse()
        montrerLecture()
        page.requestFocus()
    }

    private fun cacherClavier() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(window.decorView.windowToken, 0)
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
        outState.putBoolean("lecture", lectureAffichee)
    }

    override fun onPause() {
        super.onPause()
        if (lectureAffichee) capturerApercu()
        page.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onResume() {
        super.onResume()
        page.onResume()
        bloqueur.actif = stockage.bloquerPubs
        transmettreReglages()
        if (!lectureAffichee) remplirAccueil()
    }

    override fun onDestroy() {
        page.destroy()
        traduction.fermer()
        super.onDestroy()
    }
}
