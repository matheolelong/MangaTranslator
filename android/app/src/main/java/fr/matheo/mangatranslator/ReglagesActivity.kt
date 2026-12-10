package fr.matheo.mangatranslator

import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.materialswitch.MaterialSwitch
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Équivalent du popup de l'extension : site actuel, moteur, police, serveur,
 * token, test de connexion, cache, pubs. Les changements sont transmis à la page
 * par MainActivity au retour (onResume).
 */
class ReglagesActivity : AppCompatActivity() {

    private lateinit var stockage: Stockage
    private lateinit var serveur: EditText
    private lateinit var token: EditText
    private lateinit var cleDeepl: EditText
    private lateinit var resultat: TextView
    private var domaine = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_reglages)
        stockage = Stockage.get(this)
        domaine = intent.getStringExtra(EXTRA_DOMAINE) ?: ""

        val dp = resources.displayMetrics.density
        val entete = findViewById<View>(R.id.entete)
        val defilement = findViewById<View>(R.id.defilement)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.racine)) { _, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            entete.updatePadding(top = (4 * dp).roundToInt() + b.top)
            defilement.updatePadding(bottom = b.bottom)
            insets
        }
        findViewById<View>(R.id.retour).setOnClickListener { finish() }

        serveur = findViewById(R.id.serveur)
        token = findViewById(R.id.token)
        cleDeepl = findViewById(R.id.cle_deepl)
        resultat = findViewById(R.id.resultat)

        initSite()

        serveur.setText(stockage.serveur)
        token.setText(stockage.token)
        cleDeepl.setText(stockage.cleDeepl)
        boutonVoir(R.id.token_voir, token)
        boutonVoir(R.id.cle_deepl_voir, cleDeepl)

        initMoteurs()
        initPolices()

        findViewById<MaterialSwitch>(R.id.bulles_seules).apply {
            isChecked = stockage.bullesSeules
            setOnCheckedChangeListener { _, oui -> stockage.ecrire("bullesSeules", oui) }
        }

        findViewById<MaterialSwitch>(R.id.bloquer_pubs).apply {
            isChecked = stockage.bloquerPubs
            setOnCheckedChangeListener { _, oui -> stockage.ecrire("bloquerPubs", oui) }
        }

        findViewById<Button>(R.id.tester).setOnClickListener { tester(it as Button) }
        findViewById<Button>(R.id.vider).setOnClickListener {
            val n = stockage.viderCache()
            afficherResultat("Cache vidé ($n entrée${if (n > 1) "s" else ""}).", ok = true)
        }
    }

    /** Œil à droite d'un champ secret : affiche ou masque son contenu. */
    private fun boutonVoir(idBouton: Int, champ: EditText) {
        var visible = false
        findViewById<ImageButton>(idBouton).setOnClickListener {
            visible = !visible
            champ.inputType = InputType.TYPE_CLASS_TEXT or
                if (visible) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
            champ.typeface = ResourcesPoppins.moyenne(this)
            champ.setSelection(champ.text.length)
        }
    }

    /** Comme le champ « change » du popup : enregistré en quittant l'écran. */
    override fun onPause() {
        super.onPause()
        enregistrerChamps()
    }

    private fun enregistrerChamps() {
        stockage.ecrire(
            mapOf(
                "serveur" to serveur.text.toString().trim().trimEnd('/'),
                "token" to token.text.toString().trim(),
                "cleDeepl" to cleDeepl.text.toString().trim(),
            )
        )
    }

    // ----------------------------------------------------------- site actuel

    private fun initSite() {
        val nom = findViewById<TextView>(R.id.site_nom)
        val info = findViewById<TextView>(R.id.site_info)
        val interrupteur = findViewById<MaterialSwitch>(R.id.site_actif)
        val initiale = findViewById<TextView>(R.id.site_initiale)
        if (domaine.isEmpty()) {
            nom.text = "Aucune page ouverte"
            info.text = "Ouvre un site pour y activer la traduction"
            interrupteur.visibility = View.GONE
            initiale.text = "?"
            return
        }
        nom.text = domaine
        initiale.text = Bibliotheque.initiale(domaine)
        initiale.background.mutate().setTint(Bibliotheque.couleur(domaine))
        fun maj() {
            info.text = if (stockage.siteActif(domaine)) "Traduction activée sur ce site" else "Traduction désactivée sur ce site"
        }
        interrupteur.isChecked = stockage.siteActif(domaine)
        maj()
        interrupteur.setOnCheckedChangeListener { _, actif ->
            val sites = stockage.sites.filter { it != domaine } + (if (actif) listOf(domaine) else emptyList())
            stockage.ecrire("sites", JSONArray(sites))
            maj()
        }
    }

    // ------------------------------------------------------- listes de choix

    private fun majBlocDeepl() {
        findViewById<View>(R.id.bloc_deepl).visibility = if (stockage.moteur == "deepl") View.VISIBLE else View.GONE
    }

    private fun initMoteurs() {
        majBlocDeepl()
        ElementsReglages.moteurs(findViewById(R.id.moteurs), stockage.moteur) { cle ->
            stockage.ecrire("moteur", cle)
            majBlocDeepl()
            findViewById<TextView>(R.id.moteur_info).apply {
                visibility = View.VISIBLE
                text = "S'applique aux prochaines images (recharge la page pour tout retraduire)."
            }
        }
    }

    private fun initPolices() {
        ElementsReglages.polices(findViewById(R.id.polices), stockage.police) { stockage.ecrire("police", it) }
    }

    private fun afficherResultat(texte: String, ok: Boolean) {
        resultat.visibility = View.VISIBLE
        resultat.text = texte
        resultat.setTextColor(ContextCompat.getColor(this, if (ok) R.color.vert_texte else R.color.rouge_texte))
        resultat.background = ContextCompat.getDrawable(this, R.drawable.carte)?.mutate()?.apply {
            setTint(ContextCompat.getColor(this@ReglagesActivity, if (ok) R.color.vert_fond else R.color.rouge_fond))
        }
    }

    // ------------------------------------------------------ test connexion

    private fun tester(bouton: Button) {
        enregistrerChamps()
        bouton.isEnabled = false
        resultat.visibility = View.VISIBLE
        resultat.background = null
        resultat.setTextColor(ContextCompat.getColor(this, R.color.texte_doux))
        resultat.text = "Test en cours…"
        val base = stockage.serveur
        val cle = stockage.token
        val moteur = stockage.moteur
        val clePerso = stockage.cleDeepl
        Thread {
            val lignes = mutableListOf<String>()
            var ok = true
            try {
                if (!base.startsWith("http://") && !base.startsWith("https://")) throw Exception("URL du serveur invalide")

                // 1. /health (sans token)
                val (s1, c1) = appeler("$base/health", null, null)
                if (s1 != 200) throw Exception("/health a répondu $s1")
                lignes += "✔ Serveur joignable (version ${JSONObject(c1).optString("version")})"

                // 2. Route protégée : 401 = mauvais token ; 400 = token accepté (requête vide volontaire)
                if (cle.isEmpty()) throw Exception("Token vide")
                val (s2, _) = appeler("$base/ocr", "Bearer $cle", "{}")
                if (s2 == 401) throw Exception("Token refusé par le serveur")
                if (s2 != 400) throw Exception("/ocr a répondu $s2")
                lignes += "✔ Token accepté"

                // 3. Moteur de traduction choisi
                if (moteur == "deepl" && clePerso.isNotEmpty()) {
                    lignes += testerClePerso(clePerso)
                } else if (moteur == "deepl") {
                    val corps = JSONObject().put("texts", JSONArray(listOf("Hello! How are you?"))).put("target", "fr")
                    val (s3, c3) = appeler("$base/translate", "Bearer $cle", corps.toString())
                    if (s3 != 200) {
                        val detail = try { JSONObject(c3).optString("detail") } catch (e: Exception) { "" }
                        throw Exception("DeepL : ${detail.ifEmpty { "erreur $s3" }}")
                    }
                    val trad = JSONObject(c3).getJSONArray("translations").optString(0)
                    lignes += "✔ DeepL : « Hello! How are you? » → « $trad »"
                } else {
                    val dispo = Traduction().let { t -> try { t.disponibilite() } finally { t.fermer() } }
                    lignes += "Google hors ligne : " +
                        if (dispo == "available") "prêt" else "modèle à télécharger (un bouton apparaîtra sur la page)"
                }
            } catch (e: Exception) {
                ok = false
                lignes += "✘ " + (e.message ?: e.toString())
            }
            runOnUiThread {
                afficherResultat(lignes.joinToString("\n"), ok)
                bouton.isEnabled = true
            }
        }.start()
    }

    /** Vérifie la clé perso avec /v2/usage (ne consomme pas de caractères). */
    private fun testerClePerso(cle: String): String {
        if (!Stockage.cleDeeplValide(cle)) throw Exception("Clé DeepL perso invalide (mal copiée ?)")
        val (statut, corps) = appeler(Stockage.urlDeepl(cle) + "/v2/usage", "DeepL-Auth-Key $cle", null, "DeepL")
        if (statut == 403) throw Exception("Clé DeepL perso refusée")
        if (statut != 200) throw Exception("Clé DeepL perso : erreur $statut")
        val u = JSONObject(corps)
        val utilises = "%,d".format(Locale.FRANCE, u.optLong("character_count"))
        val limite = "%,d".format(Locale.FRANCE, u.optLong("character_limit"))
        return "✔ Clé DeepL perso acceptée ($utilises / $limite caractères ce mois-ci)"
    }

    /** (statut HTTP, corps) ; POST JSON si corps != null. */
    private fun appeler(url: String, autorisation: String?, corps: String?, nom: String = "Serveur"): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000
            c.readTimeout = 20000
            c.useCaches = false
            if (autorisation != null) c.setRequestProperty("Authorization", autorisation)
            if (corps != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(corps.toByteArray()) }
            }
            val statut = c.responseCode
            val flux = if (statut in 200..299) c.inputStream else c.errorStream
            return statut to (flux?.use { it.readBytes().decodeToString() } ?: "")
        } catch (e: IOException) {
            throw Exception("$nom injoignable : ${e.message}")
        } finally {
            c.disconnect()
        }
    }

    companion object {
        const val EXTRA_DOMAINE = "domaine"
    }
}
