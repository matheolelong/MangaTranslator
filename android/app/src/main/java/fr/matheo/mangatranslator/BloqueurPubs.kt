package fr.matheo.mangatranslator

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Bloqueur de pubs par nom de domaine : liste publique de Peter Lowe
 * (pgl.yoyo.org, ~3 500 serveurs publicitaires), téléchargée par le téléphone et
 * rafraîchie chaque semaine, plus quelques réseaux de pop-ups fréquents sur les
 * sites de scans. Un domaine bloqué bloque aussi ses sous-domaines.
 */
class BloqueurPubs(context: Context) {

    private val fichier = File(context.filesDir, "pubs.txt")

    @Volatile private var domaines: Set<String> = INTEGRES

    /** Copie du réglage, lue à chaque requête (pas d'accès à la base ici). */
    @Volatile var actif = true

    init {
        charger()
        if (!fichier.exists() || System.currentTimeMillis() - fichier.lastModified() > SEMAINE) {
            Thread(::telecharger).start()
        }
    }

    /** « chapitre.site.com » et « site.com » → même site (deux derniers éléments du nom). */
    fun memeSite(a: String?, b: String?): Boolean {
        fun racine(h: String?) = (h ?: "").lowercase().split('.').takeLast(2).joinToString(".")
        return racine(a).isNotEmpty() && racine(a) == racine(b)
    }

    /** Appelée pour chaque requête de la page (hors du fil principal). */
    fun bloque(hote: String?): Boolean {
        if (!actif || hote.isNullOrEmpty()) return false
        var h = hote.lowercase()
        while (true) {
            if (h in domaines) return true
            val point = h.indexOf('.')
            if (point < 0 || h.indexOf('.', point + 1) < 0) return false // on s'arrête avant le TLD seul
            h = h.substring(point + 1)
        }
    }

    private fun charger() {
        if (!fichier.exists()) return
        val liste = fichier.readLines().asSequence()
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && '.' in it }
            .toHashSet()
        domaines = INTEGRES + liste
    }

    private fun telecharger() {
        try {
            val c = URL(LISTE).openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 30000
            val texte = try {
                if (c.responseCode != 200) return
                c.inputStream.use { it.readBytes().decodeToString() }
            } finally {
                c.disconnect()
            }
            if (texte.lines().count { '.' in it } < 500) return // réponse anormale : on garde l'ancienne liste
            val temp = File(fichier.path + ".tmp")
            temp.writeText(texte)
            temp.renameTo(fichier)
            charger()
        } catch (e: Exception) {
            // Pas de réseau : on réessaiera au prochain lancement
        }
    }

    companion object {
        private const val SEMAINE = 7L * 24 * 3600 * 1000
        private const val LISTE =
            "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=nohtml&showintro=0&mimetype=plaintext"

        /** Réseaux de pop-ups / redirections absents de la liste publique. */
        private val INTEGRES = setOf(
            "adsterra.com", "hilltopads.net", "monetag.com", "magsrv.com", "realsrv.com",
            "tsyndicate.com", "popcash.net", "popmyads.com", "clickadu.com", "onclickads.net",
            "propellerclick.com", "admaven.com", "ad-maven.com", "adcash.com", "galaksion.com",
            "highperformanceformat.com", "profitablegatecpm.com", "effectivegatecpm.com",
            "pushub.net", "richpush.co", "evadav.com", "partners.house",
            // Vus sur comix.to (bannières et redirections AliExpress, 04/12/2026)
            "araplhn.org", "aliexpress.com", "aliexpress-media.com", "aliapp.org", "alibaba.com",
            "sharethis.com",
        )
    }
}
