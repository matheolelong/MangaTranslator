package fr.matheo.mangatranslator

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

/**
 * Équivalent de chrome.storage.local : clé → valeur JSON, dans une base SQLite.
 * Contient les réglages (serveur, token, sites…) et les caches (ocr:…, tr:…).
 * Utilisable depuis n'importe quel fil.
 */
class Stockage private constructor(context: Context) : SQLiteOpenHelper(context, "stockage.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE kv (k TEXT PRIMARY KEY, v TEXT NOT NULL, t INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, ancienne: Int, nouvelle: Int) {}

    /** Valeur JSON (String, Number, Boolean, JSONObject, JSONArray) ou null. */
    fun lire(cle: String): Any? {
        readableDatabase.rawQuery("SELECT v FROM kv WHERE k = ?", arrayOf(cle)).use { c ->
            if (!c.moveToFirst()) return null
            // Enveloppe {"v": …} : une chaîne et un objet se relisent sans ambiguïté
            return JSONObject(c.getString(0)).opt("v")
        }
    }

    fun ecrire(valeurs: Map<String, Any?>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((cle, valeur) in valeurs) {
                val ligne = ContentValues().apply {
                    put("k", cle)
                    put("v", JSONObject().put("v", valeur ?: JSONObject.NULL).toString())
                    put("t", System.currentTimeMillis())
                }
                db.insertWithOnConflict("kv", null, ligne, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun ecrire(cle: String, valeur: Any?) = ecrire(mapOf(cle to valeur))

    /** Résultats d'OCR et traductions de plus de ageMs millisecondes : supprimés ; renvoie leur nombre. */
    fun purgerCache(ageMs: Long = CACHE_MS): Int = writableDatabase.delete(
        "kv", "(k LIKE 'ocr:%' OR k LIKE 'tr:%') AND t < ?", arrayOf((System.currentTimeMillis() - ageMs).toString())
    )

    /** Supprime les résultats d'OCR et les traductions gardés ; renvoie le nombre d'entrées. */
    fun viderCache(): Int = writableDatabase.delete("kv", "k LIKE 'ocr:%' OR k LIKE 'tr:%'", null)

    // ------------------------------------------------------------ réglages

    val serveur: String
        get() = (lire("serveur") as? String)?.trim()?.trimEnd('/')?.ifEmpty { null } ?: SERVEUR_DEFAUT

    val token: String
        get() = (lire("token") as? String)?.trim() ?: ""

    val sites: List<String>
        get() {
            val a = lire("sites") as? JSONArray ?: return emptyList()
            return (0 until a.length()).mapNotNull { a.optString(it).ifEmpty { null } }
        }

    /** Clé de MOTEURS ; DeepL par défaut. */
    val moteur: String
        get() = (lire("moteur") as? String)?.takeIf { it in MOTEURS } ?: "deepl"

    /** Clé de POLICES ; Comic Neue par défaut (Comic Sans MS dans l'extension). */
    val police: String
        get() = (lire("police") as? String)?.takeIf { it in POLICES } ?: POLICE_COMIC

    /** Clé API DeepL perso, facultative (vide : clé du serveur). Jamais transmise à la page. */
    val cleDeepl: String
        get() = (lire("cleDeepl") as? String)?.trim() ?: ""

    /** Ni traduire ni recouvrir les bruitages et les mots du décor (filtre fait par content.js). */
    val bullesSeules: Boolean
        get() = lire("bullesSeules") as? Boolean ?: false

    val bloquerPubs: Boolean
        get() = lire("bloquerPubs") as? Boolean ?: true

    fun siteActif(domaine: String) = domaine.isNotEmpty() && domaine in sites

    companion object {
        @Volatile private var instance: Stockage? = null

        /** Une seule base partagée par l'appli (navigateur et écran de réglages). */
        fun get(context: Context): Stockage = instance ?: synchronized(this) {
            instance ?: Stockage(context.applicationContext).also { instance = it }
        }

        /**
         * Polices des traductions. Celles de l'extension (Comic Sans MS…) n'existent pas
         * sur Android : Comic Neue est fournie par l'app (assets/polices, licence OFL),
         * les autres sont les familles du système, reconnues aussi par la WebView.
         */
        const val POLICE_COMIC = "Comic Neue"
        const val FICHIER_COMIC = "polices/ComicNeue-Bold.ttf"

        val POLICES = linkedMapOf(
            POLICE_COMIC to "Comic Neue (comme Comic Sans MS)",
            "casual" to "Style BD (Coming Soon)",
            "sans-serif" to "Roboto",
            "sans-serif-condensed" to "Roboto condensée",
            "serif" to "Avec empattements",
            "monospace" to "Machine à écrire",
        )

        /** Texte lu et traductions gardés 24 h (comme l'extension et le serveur). */
        const val CACHE_MS = 24L * 3600 * 1000

        const val SERVEUR_DEFAUT = "https://matheolelong.ddns.net:8081/manga"

        /**
         * Moteurs de traduction proposés dans les réglages. Les clés sont celles de
         * content.js : "deepl" passe par la clé perso ou le serveur (/translate), "chrome" par l'API
         * Translator, remplacée dans l'app par ML Kit (pont.js → Traduction.kt).
         */
        val MOTEURS = linkedMapOf(
            "deepl" to "DeepL (clé perso, sinon celle du serveur)",
            "chrome" to "Google sur le téléphone (hors ligne, ML Kit)",
        )

        /** Même règle que MT.urlDeepl() : clé gratuite (se termine par « :fx ») → api-free, sinon API Pro. */
        fun urlDeepl(cle: String): String =
            if (cle.endsWith(":fx")) "https://api-free.deepl.com" else "https://api.deepl.com"

        /** Une clé mal copiée (accent, espace…) ferait échouer l'en-tête HTTP, avec la clé dans le message. */
        fun cleDeeplValide(cle: String): Boolean = cle.isNotEmpty() && cle.all { it in '!'..'~' }

        /** Même règle que MT.domaine() : sans « www. », en minuscules. */
        fun domaine(hote: String?): String = (hote ?: "").lowercase().removePrefix("www.")
    }
}
