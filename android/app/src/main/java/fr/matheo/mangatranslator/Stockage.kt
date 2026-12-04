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
class Stockage(context: Context) : SQLiteOpenHelper(context, "stockage.db", null, 1) {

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

    fun siteActif(domaine: String) = domaine.isNotEmpty() && domaine in sites

    companion object {
        const val SERVEUR_DEFAUT = "https://matheolelong.ddns.net:8081/manga"

        /**
         * Moteurs de traduction proposés dans les réglages. Les clés sont celles de
         * content.js : "deepl" passe par le serveur (/translate), "chrome" par l'API
         * Translator, remplacée dans l'app par ML Kit (pont.js → Traduction.kt).
         */
        val MOTEURS = linkedMapOf(
            "deepl" to "DeepL (via le serveur)",
            "chrome" to "Google sur le téléphone (hors ligne, ML Kit)",
        )

        /** Même règle que MT.domaine() : sans « www. », en minuscules. */
        fun domaine(hote: String?): String = (hote ?: "").lowercase().removePrefix("www.")
    }
}
