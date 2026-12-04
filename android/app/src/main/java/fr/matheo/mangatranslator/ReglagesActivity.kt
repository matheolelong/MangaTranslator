package fr.matheo.mangatranslator

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Équivalent du popup de l'extension : site actuel, serveur, token, moteur,
 * police, test de connexion, cache. Les changements sont transmis à la page
 * par MainActivity au retour (onResume).
 */
class ReglagesActivity : Activity() {

    private lateinit var stockage: Stockage
    private lateinit var serveur: EditText
    private lateinit var token: EditText
    private lateinit var resultat: TextView
    private var domaine = ""
    private var tokenVisible = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_reglages)
        stockage = Stockage.get(this)
        domaine = intent.getStringExtra(EXTRA_DOMAINE) ?: ""

        serveur = findViewById(R.id.serveur)
        token = findViewById(R.id.token)
        resultat = findViewById(R.id.resultat)

        initSite()

        serveur.setText(stockage.serveur)
        token.setText(stockage.token)
        findViewById<ImageButton>(R.id.token_voir).setOnClickListener {
            tokenVisible = !tokenVisible
            token.inputType = InputType.TYPE_CLASS_TEXT or
                if (tokenVisible) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
            token.setSelection(token.text.length)
        }

        choix(findViewById(R.id.moteurs), Stockage.MOTEURS, stockage.moteur, police = false) {
            stockage.ecrire("moteur", it)
            findViewById<TextView>(R.id.moteur_info).text =
                "S'applique aux prochaines images (recharge la page pour tout retraduire)."
        }
        choix(findViewById(R.id.polices), Stockage.POLICES, stockage.police, police = true) {
            stockage.ecrire("police", it)
        }

        findViewById<CheckBox>(R.id.bloquer_pubs).apply {
            isChecked = stockage.bloquerPubs
            setOnCheckedChangeListener { _, oui -> stockage.ecrire("bloquerPubs", oui) }
        }

        findViewById<Button>(R.id.tester).setOnClickListener { tester(it as Button) }
        findViewById<Button>(R.id.vider).setOnClickListener {
            val n = stockage.viderCache()
            resultat.setTextColor(VERT)
            resultat.text = "Cache vidé ($n entrée${if (n > 1) "s" else ""})."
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
            )
        )
    }

    // ----------------------------------------------------------- site actuel

    private fun initSite() {
        val nom = findViewById<TextView>(R.id.site_nom)
        val bouton = findViewById<Button>(R.id.site_bouton)
        val info = findViewById<TextView>(R.id.site_info)
        if (domaine.isEmpty()) {
            nom.text = "Aucune page ouverte"
            bouton.visibility = View.GONE
            return
        }
        nom.text = domaine
        fun maj() {
            bouton.text = if (stockage.siteActif(domaine)) "Désactiver" else "Activer"
        }
        maj()
        bouton.setOnClickListener {
            val actif = !stockage.siteActif(domaine)
            val sites = stockage.sites.filter { it != domaine } + (if (actif) listOf(domaine) else emptyList())
            stockage.ecrire("sites", JSONArray(sites))
            maj()
            info.text = if (actif) "Activé : la traduction démarre en revenant sur la page."
            else "Désactivé : les traductions sont retirées de la page."
        }
    }

    // ------------------------------------------------------- listes de choix

    private fun choix(
        groupe: RadioGroup,
        options: Map<String, String>,
        actuel: String,
        police: Boolean,
        surChoix: (String) -> Unit,
    ) {
        for ((cle, nom) in options) {
            groupe.addView(RadioButton(this).apply {
                id = View.generateViewId()
                text = nom
                tag = cle
                isChecked = cle == actuel
                if (police) { // aperçu de la police
                    typeface = if (cle == Stockage.POLICE_COMIC) Typeface.createFromAsset(assets, Stockage.FICHIER_COMIC)
                    else Typeface.create(cle, Typeface.NORMAL)
                }
            })
        }
        groupe.setOnCheckedChangeListener { g, id ->
            (g.findViewById<RadioButton>(id)?.tag as? String)?.let(surChoix)
        }
    }

    // ------------------------------------------------------ test connexion

    private fun tester(bouton: Button) {
        enregistrerChamps()
        bouton.isEnabled = false
        resultat.setTextColor(GRIS)
        resultat.text = "Test en cours…"
        val base = stockage.serveur
        val cle = stockage.token
        val moteur = stockage.moteur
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
                val (s2, _) = appeler("$base/ocr", cle, "{}")
                if (s2 == 401) throw Exception("Token refusé par le serveur")
                if (s2 != 400) throw Exception("/ocr a répondu $s2")
                lignes += "✔ Token accepté"

                // 3. Moteur de traduction choisi
                if (moteur == "deepl") {
                    val corps = JSONObject().put("texts", JSONArray(listOf("Hello! How are you?"))).put("target", "fr")
                    val (s3, c3) = appeler("$base/translate", cle, corps.toString())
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
                resultat.setTextColor(if (ok) VERT else ROUGE)
                resultat.text = lignes.joinToString("\n")
                bouton.isEnabled = true
            }
        }.start()
    }

    /** (statut HTTP, corps) ; POST JSON si corps != null. */
    private fun appeler(url: String, cle: String?, corps: String?): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000
            c.readTimeout = 20000
            c.useCaches = false
            if (cle != null) c.setRequestProperty("Authorization", "Bearer $cle")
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
            throw Exception("Serveur injoignable : ${e.message}")
        } finally {
            c.disconnect()
        }
    }

    companion object {
        const val EXTRA_DOMAINE = "domaine"
        private const val VERT = 0xFF86EFAC.toInt()
        private const val ROUGE = 0xFFFCA5A5.toInt()
        private const val GRIS = 0xFFBBBBBB.toInt()
    }
}
