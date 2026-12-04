package fr.matheo.mangatranslator

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Reçoit les messages de pont.js (objet mtPont de la page) et y répond.
 *
 * Le script injecté vit dans le même monde JavaScript que le site : n'importe quel
 * script de la page peut donc aussi parler à mtPont. D'où les garde-fous :
 * seulement le cadre principal, le token n'est jamais renvoyé, la page ne peut
 * écrire que dans le cache des traductions, et l'OCR ne marche que sur les sites activés.
 */
class Pont(
    private val stockage: Stockage,
    private val ocr: MoteurOcr,
    private val traduction: Traduction,
    private val surErreur: (String) -> Unit,
    /** Avancement de la page : (images traitées, images demandées). Fil principal. */
    private val surActivite: (Int, Int) -> Unit,
) : WebViewCompat.WebMessageListener {

    // Compteurs d'images de la page affichée ; la génération ignore les réponses d'une page quittée
    private var generation = 0
    private var demandees = 0
    private var traitees = 0

    /** Nouvelle page : compteurs à zéro. Fil principal. */
    fun nouvellePage() {
        generation++
        demandees = 0
        traitees = 0
        surActivite(0, 0)
    }

    private val principal = Handler(Looper.getMainLooper())
    private val travail = Executors.newCachedThreadPool()

    /** Page affichée (Referer des images). Mise à jour par MainActivity. */
    @Volatile var urlPage: String = ""

    /** Dernière page qui nous a parlé : c'est à elle qu'on envoie les événements. */
    private var proxyActuel: JavaScriptReplyProxy? = null

    override fun onPostMessage(
        view: WebView,
        message: WebMessageCompat,
        sourceOrigin: Uri,
        isMainFrame: Boolean,
        replyProxy: JavaScriptReplyProxy,
    ) {
        if (!isMainFrame) return
        val m = try {
            JSONObject(message.data ?: return)
        } catch (e: JSONException) {
            return
        }
        val id = m.opt("id") ?: return
        proxyActuel = replyProxy
        val domaine = Stockage.domaine(sourceOrigin.host)
        val page = urlPage
        val estOcr = m.optString("type") == "message" && m.optJSONObject("msg")?.optString("type") == "ocr"
        val gen = generation
        if (estOcr) {
            demandees++
            surActivite(traitees, demandees)
        }
        travail.execute {
            val reponse = JSONObject().put("id", id)
            try {
                reponse.put("r", traiter(m, domaine, page))
            } catch (e: Exception) {
                reponse.put("erreur", e.message ?: e.toString())
            }
            principal.post {
                replyProxy.postMessage(reponse.toString())
                if (estOcr && gen == generation) {
                    traitees++
                    surActivite(traitees, demandees)
                }
            }
        }
    }

    /** Prévient la page d'un changement de réglage (comme chrome.storage.onChanged). */
    fun signalerChangement(cle: String, valeur: Any) {
        val changements = JSONObject().put(cle, JSONObject().put("newValue", valeur))
        val evenement = JSONObject().put("evenement", "stockage").put("changements", changements)
        proxyActuel?.postMessage(evenement.toString())
    }

    /** Message pour content.js (comme chrome.tabs.sendMessage). */
    fun envoyerMessage(msg: JSONObject) {
        proxyActuel?.postMessage(JSONObject().put("evenement", "message").put("msg", msg).toString())
    }

    private fun traiter(m: JSONObject, domaine: String, page: String): Any = when (m.optString("type")) {
        "lire" -> lire(m.optJSONArray("cles"))
        "ecrire" -> {
            val valeurs = m.optJSONObject("valeurs") ?: JSONObject()
            val aEcrire = valeurs.keys().asSequence()
                .filter { it.startsWith("tr:") }
                .associateWith { valeurs.get(it) }
            if (aEcrire.isNotEmpty()) stockage.ecrire(aEcrire)
            JSONObject.NULL
        }
        "message" -> message(m.optJSONObject("msg") ?: JSONObject(), domaine, page)
        "traducteur" -> {
            // Remplaçant de l'API Translator de Chrome (voir pont.js)
            if (!stockage.siteActif(domaine)) throw IllegalStateException("MangaTranslator n'est pas activé sur ce site")
            try {
                traducteur(m)
            } catch (e: Exception) {
                val texte = e.message ?: e.toString()
                principal.post { surErreur(texte) }
                throw e
            }
        }
        else -> throw IllegalArgumentException("type de message inconnu")
    }

    private fun traducteur(m: JSONObject): Any = when (m.optString("action")) {
        "dispo" -> traduction.disponibilite()
        "preparer" -> {
            traduction.preparer()
            JSONObject.NULL
        }
        "traduire" -> traduction.traduire(m.optString("texte"))
        else -> throw IllegalArgumentException("action inconnue")
    }

    private fun lire(cles: JSONArray?): JSONObject {
        val res = JSONObject()
        val liste = if (cles == null) REGLAGES_LISIBLES else (0 until cles.length()).map { cles.optString(it) }
        for (cle in liste) {
            if (cle !in REGLAGES_LISIBLES && !cle.startsWith("tr:")) continue // jamais le token
            stockage.lire(cle)?.let { res.put(cle, it) }
        }
        // Moteur de traduction : DeepL par défaut dans l'app (voir Stockage.MOTEURS)
        if ("moteur" in liste) res.put("moteur", stockage.moteur)
        if ("police" in liste) res.put("police", stockage.police)
        return res
    }

    /** Réponse au format de background.js : { ok: true, … } ou { ok: false, erreur }. */
    private fun message(msg: JSONObject, domaine: String, page: String): JSONObject {
        val type = msg.optString("type")
        return try {
            if (!stockage.siteActif(domaine)) throw ErreurOcr("MangaTranslator n'est pas activé sur ce site", true)
            when (type) {
                "ocr" -> JSONObject().put("ok", true).put("res", ocr.ocr(msg.getString("src"), msg.optString("page", page)))
                "jonction" -> JSONObject().put("ok", true)
                    .put("res", ocr.jonction(msg.getString("haut"), msg.getString("bas"), page))
                "traduire" -> {
                    val t = msg.getJSONArray("textes")
                    val textes = (0 until t.length()).map { t.optString(it) }
                    JSONObject().put("ok", true).put("traductions", ocr.traduireDeepL(textes))
                }
                else -> throw IllegalArgumentException("message inconnu : $type")
            }
        } catch (e: Exception) {
            val texte = e.message ?: e.toString()
            if (type == "ocr" || type == "traduire") {
                val affiche = if (type == "traduire") "traduction DeepL impossible : $texte" else texte
                principal.post { surErreur(affiche) }
            }
            JSONObject().put("ok", false).put("erreur", texte)
        }
    }

    companion object {
        private val REGLAGES_LISIBLES = listOf("serveur", "moteur", "police", "sites")
    }
}
