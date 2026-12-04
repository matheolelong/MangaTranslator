package fr.matheo.mangatranslator

import android.content.res.ColorStateList
import android.graphics.Typeface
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
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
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
    private lateinit var resultat: TextView
    private var domaine = ""
    private var tokenVisible = false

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
        resultat = findViewById(R.id.resultat)

        initSite()

        serveur.setText(stockage.serveur)
        token.setText(stockage.token)
        findViewById<ImageButton>(R.id.token_voir).setOnClickListener {
            tokenVisible = !tokenVisible
            token.inputType = InputType.TYPE_CLASS_TEXT or
                if (tokenVisible) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
            token.typeface = ResourcesPoppins.moyenne(this)
            token.setSelection(token.text.length)
        }

        initMoteurs()
        initPolices()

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

    /** Sélecteur DeepL / Google (boutons collés). */
    private fun initMoteurs() {
        val groupe = findViewById<MaterialButtonToggleGroup>(R.id.moteurs)
        val noms = mapOf("deepl" to "DeepL", "chrome" to "Google hors ligne")
        val ambre = ContextCompat.getColor(this, R.color.ambre)
        val fond = ContextCompat.getColor(this, R.color.fond)
        val blanc = ContextCompat.getColor(this, R.color.texte)
        val carte = ContextCompat.getColor(this, R.color.carte)
        val etats = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        for (cle in Stockage.MOTEURS.keys) {
            val b = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                id = View.generateViewId()
                text = noms[cle] ?: cle
                tag = cle
                isAllCaps = false
                typeface = ResourcesPoppins.demiGras(this@ReglagesActivity)
                backgroundTintList = ColorStateList(etats, intArrayOf(ambre, carte))
                setTextColor(ColorStateList(etats, intArrayOf(fond, blanc)))
                strokeWidth = 0
                insetTop = 0
                insetBottom = 0
                minHeight = (48 * resources.displayMetrics.density).roundToInt()
            }
            groupe.addView(b, android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (cle == stockage.moteur) groupe.check(b.id)
        }
        groupe.addOnButtonCheckedListener { g, id, coche ->
            if (!coche) return@addOnButtonCheckedListener
            val cle = g.findViewById<View>(id)?.tag as? String ?: return@addOnButtonCheckedListener
            if (cle == stockage.moteur) return@addOnButtonCheckedListener
            stockage.ecrire("moteur", cle)
            findViewById<TextView>(R.id.moteur_info).apply {
                visibility = View.VISIBLE
                text = "S'applique aux prochaines images (recharge la page pour tout retraduire)."
            }
        }
    }

    /** Pastilles des polices, chacune écrite dans sa police. */
    private fun initPolices() {
        val groupe = findViewById<ChipGroup>(R.id.polices)
        val blanc = ContextCompat.getColor(this, R.color.texte)
        val fond = ContextCompat.getColor(this, R.color.fond)
        val bordure = ContextCompat.getColor(this, R.color.bordure)
        val etats = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        for ((cle, nom) in Stockage.POLICES) {
            val puce = Chip(this).apply {
                id = View.generateViewId()
                text = nom.substringBefore(" (")
                tag = cle
                isCheckable = true
                isCheckedIconVisible = false
                typeface = if (cle == Stockage.POLICE_COMIC) Typeface.createFromAsset(assets, Stockage.FICHIER_COMIC)
                else Typeface.create(cle, Typeface.NORMAL)
                textSize = 14f
                chipBackgroundColor = ColorStateList(etats, intArrayOf(blanc, android.graphics.Color.TRANSPARENT))
                setTextColor(ColorStateList(etats, intArrayOf(fond, blanc)))
                chipStrokeColor = ColorStateList(etats, intArrayOf(blanc, bordure))
                chipStrokeWidth = resources.displayMetrics.density
                chipMinHeight = 40 * resources.displayMetrics.density
                isChecked = cle == stockage.police
            }
            groupe.addView(puce)
        }
        groupe.setOnCheckedStateChangeListener { g, ids ->
            val cle = ids.firstOrNull()?.let { g.findViewById<View>(it)?.tag as? String } ?: return@setOnCheckedStateChangeListener
            stockage.ecrire("police", cle)
        }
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
                afficherResultat(lignes.joinToString("\n"), ok)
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
    }
}
