package fr.matheo.mangatranslator

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.util.Base64
import android.webkit.CookieManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Semaphore
import kotlin.math.min
import kotlin.math.roundToInt

/** definitive = inutile de réessayer (token refusé, image introuvable…). */
class ErreurOcr(message: String, val definitive: Boolean = false) : Exception(message)

/**
 * Portage de background.js : télécharge les images (avec les cookies et le Referer
 * du site, sans blocage CORS) et les envoie au serveur OCR. Fonctions bloquantes,
 * à appeler hors du fil principal.
 */
class MoteurOcr(private val stockage: Stockage, private val userAgent: String) {

    private val places = Semaphore(MAX_SIMULTANES)
    private val enCours = ConcurrentHashMap<String, CompletableFuture<JSONObject>>()

    // --------------------------------------------------------- points d'entrée

    fun ocr(src: String, page: String): JSONObject {
        val cle = "ocr:" + (if (src.startsWith("data:")) "data:" + sha1(src) else src)
        return unSeulAppel(cle) {
            var derniere: Exception? = null
            for (essai in 0 until 2) {
                if (essai > 0) Thread.sleep(DELAI_REESSAI)
                try {
                    return@unSeulAppel avecPlace { ocrUneFois(src, page) }
                } catch (e: ErreurOcr) {
                    derniere = e
                    if (e.definitive) break
                } catch (e: Exception) {
                    derniere = e
                }
            }
            throw derniere!!
        }
    }

    fun jonction(haut: String, bas: String, page: String): JSONObject =
        unSeulAppel("ocr:jonction:" + sha1("$haut|$bas")) { avecPlace { jonctionUneFois(haut, bas, page) } }

    fun traduireDeepL(textes: List<String>): JSONArray {
        val resultat = JSONArray()
        val cle = stockage.cleDeepl
        for (paquet in textes.chunked(50)) { // 50 textes max par appel DeepL
            if (cle.isNotEmpty()) {
                deeplDirect(cle, paquet).forEach { resultat.put(it) }
                continue
            }
            val corps = JSONObject().put("texts", JSONArray(paquet)).put("target", "fr")
            val res = appelServeur("/translate", corps.toString().toByteArray(), "application/json")
            val t = res.getJSONArray("translations")
            for (i in 0 until t.length()) resultat.put(t.get(i))
        }
        return resultat
    }

    /** Appel direct à DeepL avec la clé perso, sans passer par le serveur (comme background.js). */
    private fun deeplDirect(cle: String, textes: List<String>): List<String> {
        if (!Stockage.cleDeeplValide(cle)) throw ErreurOcr("clé DeepL perso invalide (vérifie les réglages ⚙)", true)
        val corps = JSONObject().put("text", JSONArray(textes)).put("source_lang", "EN").put("target_lang", "FR")
            .toString().toByteArray()
        val c = URL(Stockage.urlDeepl(cle) + "/v2/translate").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 15000
            c.readTimeout = 30000
            c.useCaches = false
            c.setRequestProperty("Authorization", "DeepL-Auth-Key $cle")
            c.setRequestProperty("Content-Type", "application/json")
            c.setFixedLengthStreamingMode(corps.size)
            val (statut, reponse) = try {
                c.outputStream.use { it.write(corps) }
                val s = c.responseCode
                s to (if (s == 200) c.inputStream.use { it.readBytes().decodeToString() } else "")
            } catch (e: SocketTimeoutException) {
                throw ErreurOcr("délai dépassé")
            } catch (e: IOException) {
                throw ErreurOcr("DeepL injoignable")
            }
            when (statut) {
                200 -> Unit
                403 -> throw ErreurOcr("clé DeepL perso refusée (vérifie les réglages ⚙)", true)
                456 -> throw ErreurOcr("quota DeepL du mois épuisé (clé perso)", true)
                429 -> throw ErreurOcr("trop de requêtes, réessaie plus tard")
                else -> throw ErreurOcr("erreur $statut")
            }
            val t = JSONObject(reponse).optJSONArray("translations")
            if (t == null || t.length() != textes.size) throw ErreurOcr("réponse incomplète")
            return (0 until t.length()).map { t.getJSONObject(it).getString("text") }
        } finally {
            c.disconnect()
        }
    }

    // ------------------------------------------------------------- utilitaires

    /** Cache + une seule requête à la fois pour une même clé (comme enCours dans background.js). */
    private fun unSeulAppel(cle: String, calcul: () -> JSONObject): JSONObject {
        (stockage.lire(cle) as? JSONObject)?.let { return it.put("cache", true) }
        val nouveau = CompletableFuture<JSONObject>()
        val existant = enCours.putIfAbsent(cle, nouveau)
        if (existant != null) {
            try {
                return existant.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        }
        try {
            val res = calcul()
            if (!res.optBoolean("skipped")) stockage.ecrire(cle, res)
            nouveau.complete(res)
            return res
        } catch (e: Exception) {
            nouveau.completeExceptionally(e)
            throw e
        } finally {
            enCours.remove(cle)
        }
    }

    private fun <T> avecPlace(tache: () -> T): T {
        places.acquire()
        try {
            return tache()
        } finally {
            places.release()
        }
    }

    private fun sha1(texte: String): String =
        MessageDigest.getInstance("SHA-1").digest(texte.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun lireTout(flux: InputStream, max: Int): ByteArray {
        val sortie = ByteArrayOutputStream()
        val tampon = ByteArray(64 * 1024)
        while (true) {
            val n = flux.read(tampon)
            if (n < 0) break
            sortie.write(tampon, 0, n)
            if (sortie.size() > max) throw ErreurOcr("Image trop lourde (max 20 Mo)", true)
        }
        return sortie.toByteArray()
    }

    // ------------------------------------------------- 1. télécharger l'image

    /**
     * Comme l'extension (dont le service worker n'envoie pas de Referer), on essaie
     * d'abord sans Referer : certains hébergeurs refusent toute requête qui en a un
     * (ex. comix.to → 403). D'autres l'exigent : nouvel essai avec, si refus.
     */
    private fun telechargerImage(src: String, page: String): ByteArray = try {
        telechargerImage(src, page, avecReferer = false)
    } catch (e: RefusSite) {
        if (page.isEmpty()) throw e
        telechargerImage(src, page, avecReferer = true)
    }

    /** 401 / 403 du site d'images : vaut la peine de réessayer autrement. */
    private class RefusSite(statut: Int) : IOException("HTTP $statut")

    private fun telechargerImage(src: String, page: String, avecReferer: Boolean): ByteArray {
        if (src.startsWith("data:")) {
            val virgule = src.indexOf(',')
            if (virgule < 0) throw ErreurOcr("data: URL invalide", true)
            val entete = src.substring(5, virgule)
            val contenu = src.substring(virgule + 1)
            return if (entete.endsWith(";base64")) Base64.decode(contenu, Base64.DEFAULT)
            else URLDecoder.decode(contenu, "UTF-8").toByteArray(Charsets.ISO_8859_1)
        }
        if (!src.startsWith("http://") && !src.startsWith("https://")) {
            throw ErreurOcr("Image illisible (${src.substringBefore(':')}:)", true)
        }
        var url = src
        // HttpURLConnection ne suit pas les redirections http ↔ https : on les suit à la main
        for (saut in 0 until 5) {
            val c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15000
            c.readTimeout = 15000
            c.useCaches = true // HttpResponseCache installé par MainActivity
            c.setRequestProperty("User-Agent", userAgent)
            c.setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
            if (avecReferer) c.setRequestProperty("Referer", page)
            CookieManager.getInstance().getCookie(url)?.let { c.setRequestProperty("Cookie", it) }
            try {
                val statut = c.responseCode
                if (statut in 300..399) {
                    val cible = c.getHeaderField("Location") ?: throw IOException("redirection sans Location")
                    url = URL(URL(url), cible).toString()
                    continue
                }
                if (statut == 404 || statut == 410) throw ErreurOcr("Image introuvable ($statut)", true)
                if (statut == 401 || statut == 403) throw RefusSite(statut)
                if (statut !in 200..299) throw IOException("HTTP $statut")
                val type = c.contentType ?: ""
                if (type.isNotEmpty() && !type.startsWith("image/") && !type.startsWith("application/octet-stream")) {
                    throw IOException("pas une image ($type)") // ex. page HTML anti-hotlink
                }
                return c.inputStream.use { lireTout(it, TAILLE_MAX) }
            } finally {
                c.disconnect()
            }
        }
        throw IOException("trop de redirections")
    }

    // ------------------------------------------------------- 2. appel serveur

    private fun appelServeur(chemin: String, corps: ByteArray, type: String): JSONObject {
        val token = stockage.token
        if (token.isEmpty()) throw ErreurOcr("Token non réglé (bouton ⚙)", true)
        val c = try {
            (URL(stockage.serveur + chemin).openConnection() as HttpURLConnection)
        } catch (e: IOException) {
            throw ErreurOcr("Adresse du serveur invalide", true)
        }
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 15000
            c.readTimeout = 60000
            c.useCaches = false
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Content-Type", type)
            c.setFixedLengthStreamingMode(corps.size)
            val statut = try {
                c.outputStream.use { it.write(corps) }
                c.responseCode
            } catch (e: SocketTimeoutException) {
                throw ErreurOcr("Serveur OCR : délai dépassé")
            } catch (e: IOException) {
                throw ErreurOcr("Serveur OCR injoignable")
            }
            if (statut in 200..299) return JSONObject(c.inputStream.use { it.readBytes() }.decodeToString())
            val detail = try {
                c.errorStream?.use { JSONObject(it.readBytes().decodeToString()).optString("detail") } ?: ""
            } catch (e: Exception) {
                ""
            }
            erreurStatut(statut, detail)
        } finally {
            c.disconnect()
        }
    }

    private fun erreurStatut(statut: Int, detail: String): Nothing {
        if (statut == 401) throw ErreurOcr("Token refusé par le serveur (vérifie les réglages ⚙)", true)
        val definitive = statut in listOf(400, 403, 413, 415)
        throw ErreurOcr("Serveur : ${detail.ifEmpty { "erreur $statut" }}", definitive)
    }

    private fun multipart(octets: ByteArray, nom: String): Pair<ByteArray, String> {
        val frontiere = "----MangaTranslator" + System.nanoTime()
        val sortie = ByteArrayOutputStream()
        sortie.write(
            ("--$frontiere\r\nContent-Disposition: form-data; name=\"image\"; filename=\"$nom\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n").toByteArray()
        )
        sortie.write(octets)
        sortie.write("\r\n--$frontiere--\r\n".toByteArray())
        return sortie.toByteArray() to "multipart/form-data; boundary=$frontiere"
    }

    /** Envoie l'image, ou à défaut l'URL + Referer pour que le serveur la télécharge. */
    private fun ocrUneFois(src: String, page: String): JSONObject {
        val octets = try {
            telechargerImage(src, page)
        } catch (e: ErreurOcr) {
            throw e
        } catch (e: Exception) {
            if (!src.startsWith("http")) throw ErreurOcr("Image illisible (${e.message})", true)
            val raison = if (e is SocketTimeoutException) "délai dépassé" else e.message ?: e.toString()
            val corps = JSONObject().put("url", src)
            if (page.isNotEmpty()) corps.put("referer", page)
            return try {
                appelServeur("/ocr", corps.toString().toByteArray(), "application/json")
            } catch (e2: ErreurOcr) {
                // Les deux essais ont échoué : on montre les deux raisons
                throw ErreurOcr("image refusée — téléphone : $raison ; ${e2.message}", e2.definitive)
            }
        }
        val (corps, type) = multipart(octets, "image")
        return appelServeur("/ocr", corps, type)
    }

    // ------------------------------------------------- jonction entre 2 images
    // Texte coupé entre deux images empilées : on colle le bas de l'image du haut
    // et le haut de celle du bas, et on lit cette bande.

    /** Image décodée par morceaux (BitmapRegionDecoder) : un webtoon de 15 000 px ne tient pas en mémoire. */
    private class Image(private val octets: ByteArray) {
        private val decodeur: BitmapRegionDecoder? = try {
            if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(octets, 0, octets.size)
            else @Suppress("DEPRECATION") BitmapRegionDecoder.newInstance(octets, 0, octets.size, false)
        } catch (e: IOException) {
            null // format non géré par morceaux (ex. GIF) : décodage complet
        }
        private val complete: Bitmap? by lazy { BitmapFactory.decodeByteArray(octets, 0, octets.size) }

        val largeur: Int = decodeur?.width ?: complete?.width ?: throw IOException("image illisible")
        val hauteur: Int = decodeur?.height ?: complete!!.height

        fun region(r: Rect): Bitmap =
            decodeur?.decodeRegion(r, null) ?: Bitmap.createBitmap(complete!!, r.left, r.top, r.width(), r.height())

        fun liberer() = decodeur?.recycle()
    }

    private fun jonctionUneFois(srcHaut: String, srcBas: String, page: String): JSONObject {
        val a = Image(telechargerImage(srcHaut, page))
        val b = Image(telechargerImage(srcBas, page))
        try {
            val w = a.largeur
            val hautH = a.hauteur
            val echelle = w.toDouble() / b.largeur // l'image du bas est mise à la largeur de celle du haut
            val bande = (BANDE_RATIO * w).roundToInt()
            val hA = min(hautH, bande)
            val hB = min((b.hauteur * echelle).roundToInt(), bande)
            val hSourceB = (hB / echelle).roundToInt().coerceIn(1, b.hauteur)

            val morceauA = a.region(Rect(0, hautH - hA, w, hautH))
            val morceauB = b.region(Rect(0, 0, b.largeur, hSourceB))
            val toile = Bitmap.createBitmap(w, hA + hB, Bitmap.Config.ARGB_8888)
            Canvas(toile).apply {
                drawBitmap(morceauA, 0f, 0f, null)
                drawBitmap(morceauB, null, Rect(0, hA, w, hA + hB), Paint(Paint.FILTER_BITMAP_FLAG))
            }
            morceauA.recycle()
            morceauB.recycle()
            val png = ByteArrayOutputStream().also { toile.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            toile.recycle()

            val (corps, type) = multipart(png, "jonction.png")
            val res = appelServeur("/ocr", corps, type)
            // On ne garde que les bulles qui traversent la ligne de coupe, en coordonnées de l'image du haut
            val decalage = hautH - hA
            val blocs = JSONArray()
            val tous = res.optJSONArray("blocks") ?: JSONArray()
            for (i in 0 until tous.length()) {
                val bl = tous.getJSONObject(i)
                val y = bl.getDouble("y")
                val h = bl.getDouble("h")
                if (y < hA - 2 && y + h > hA + 2) blocs.put(bl.put("y", y + decalage))
            }
            return JSONObject()
                .put("blocks", blocs)
                .put("hautW", w).put("hautH", hautH)
                .put("basW", b.largeur).put("basH", b.hauteur)
        } finally {
            a.liberer()
            b.liberer()
        }
    }

    companion object {
        private const val MAX_SIMULTANES = 4
        private const val DELAI_REESSAI = 2000L
        private const val TAILLE_MAX = 20 * 1024 * 1024
        private const val BANDE_RATIO = 0.6
    }
}
