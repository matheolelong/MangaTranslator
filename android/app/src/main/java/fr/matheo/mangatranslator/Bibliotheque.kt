package fr.matheo.mangatranslator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Une page enregistrée (favori ou historique). */
data class Entree(val titre: String, val url: String, val quand: Long = 0) {
    val site: String get() = Stockage.domaine(Uri.parse(url).host)
}

/**
 * Favoris, historique (« Reprendre la lecture », « Récemment ouverts ») et
 * aperçus des pages (petites captures en JPEG dans filesDir/apercus).
 */
class Bibliotheque(context: Context) {

    private val prefs = context.getSharedPreferences("navigation", Context.MODE_PRIVATE)
    private val dossierApercus = File(context.filesDir, "apercus").apply { mkdirs() }

    // ------------------------------------------------------------------ favoris

    fun favoris(): List<Entree> = lire("favoris")

    fun estFavori(url: String?) = url != null && favoris().any { it.url == url }

    /** Ajoute ou retire ; renvoie true si la page est maintenant un favori. */
    fun basculerFavori(titre: String, url: String): Boolean {
        val liste = favoris()
        return if (liste.any { it.url == url }) {
            ecrire("favoris", liste.filter { it.url != url })
            false
        } else {
            ecrire("favoris", liste + Entree(titre, url, System.currentTimeMillis()))
            true
        }
    }

    fun retirerFavori(url: String) = ecrire("favoris", favoris().filter { it.url != url })

    // --------------------------------------------------------------- historique

    fun historique(): List<Entree> = lire("historique")

    /** Page affichée : remontée en tête de l'historique (20 pages au plus). */
    fun noter(titre: String, url: String) {
        val liste = listOf(Entree(titre, url, System.currentTimeMillis())) +
            historique().filter { it.url != url }
        ecrire("historique", liste.take(MAX_HISTORIQUE))
        nettoyerApercus()
    }

    // ------------------------------------------------------------------ aperçus

    private fun fichierApercu(url: String): File {
        val h = MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dossierApercus, h.take(20) + ".jpg")
    }

    fun apercu(url: String): Bitmap? = fichierApercu(url).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }

    /** À appeler hors du fil principal. */
    fun garderApercu(url: String, image: Bitmap) {
        val f = fichierApercu(url)
        val temp = File(f.path + ".tmp")
        temp.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 82, it) }
        temp.renameTo(f)
    }

    /** Supprime les aperçus des pages qui ne sont plus ni dans l'historique ni dans les favoris. */
    private fun nettoyerApercus() {
        val gardes = (historique() + favoris()).map { fichierApercu(it.url).name }.toSet()
        dossierApercus.listFiles()?.forEach { if (it.name !in gardes && !it.name.endsWith(".tmp")) it.delete() }
    }

    // ------------------------------------------------------------- utilitaires

    private fun lire(cle: String): List<Entree> {
        val a = try {
            JSONArray(prefs.getString(cle, "[]"))
        } catch (e: Exception) {
            JSONArray()
        }
        return (0 until a.length()).mapNotNull { i ->
            a.optJSONObject(i)?.let { Entree(it.optString("titre"), it.optString("url"), it.optLong("quand")) }
        }.filter { it.url.isNotEmpty() }
    }

    private fun ecrire(cle: String, liste: List<Entree>) {
        val a = JSONArray()
        for (e in liste) a.put(JSONObject().put("titre", e.titre).put("url", e.url).put("quand", e.quand))
        prefs.edit().putString(cle, a.toString()).apply()
    }

    companion object {
        private const val MAX_HISTORIQUE = 20

        /** Couleurs des tuiles (choisie d'après le nom du site, toujours la même). */
        private val COULEURS = intArrayOf(
            0xFFE2553D.toInt(), 0xFFFF6740.toInt(), 0xFF3B82F6.toInt(), 0xFF8B5CF6.toInt(),
            0xFF10B981.toInt(), 0xFFEC4899.toInt(), 0xFF0EA5E9.toInt(), 0xFFF59E0B.toInt(),
        )

        fun couleur(texte: String): Int = COULEURS[Math.floorMod(texte.hashCode(), COULEURS.size)]

        fun initiale(texte: String): String =
            texte.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "?"

        /** « il y a 5 min », « hier »… */
        fun ilYa(quand: Long): String {
            if (quand <= 0) return ""
            val min = (System.currentTimeMillis() - quand) / 60000
            return when {
                min < 1 -> "à l'instant"
                min < 60 -> "il y a $min min"
                min < 24 * 60 -> "il y a ${min / 60} h"
                min < 48 * 60 -> "hier"
                else -> "il y a ${min / (24 * 60)} jours"
            }
        }
    }
}
