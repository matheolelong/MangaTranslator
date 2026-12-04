package fr.matheo.mangatranslator

import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * Traduction anglais → français sur le téléphone avec ML Kit (hors ligne une fois
 * le modèle téléchargé, ~30 Mo). Sert de remplaçant à l'API Translator de Chrome,
 * absente de la WebView. Fonctions bloquantes, à appeler hors du fil principal.
 */
class Traduction {

    private val traducteur = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH)
            .setTargetLanguage(TranslateLanguage.FRENCH)
            .build()
    )

    /** Mêmes valeurs que Translator.availability() : "available" ou "downloadable". */
    fun disponibilite(): String {
        val modele = TranslateRemoteModel.Builder(TranslateLanguage.FRENCH).build()
        val present = attendre(RemoteModelManager.getInstance().isModelDownloaded(modele), 15)
        return if (present == true) "available" else "downloadable"
    }

    /** Télécharge le modèle si besoin (une seule fois). */
    fun preparer() {
        attendre(traducteur.downloadModelIfNeeded(DownloadConditions.Builder().build()), 600)
    }

    fun traduire(texte: String): String = attendre(traducteur.translate(texte), 60)

    fun fermer() = traducteur.close()

    private fun <T> attendre(tache: com.google.android.gms.tasks.Task<T>, secondes: Long): T = try {
        Tasks.await(tache, secondes, TimeUnit.SECONDS)
    } catch (e: ExecutionException) {
        throw Exception("traduction : " + (e.cause?.message ?: e.message), e.cause)
    } catch (e: java.util.concurrent.TimeoutException) {
        throw Exception("traduction : délai dépassé")
    }
}
