package fr.matheo.mangatranslator

import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/**
 * Captures des écrans (sans téléphone) pour vérifier le design :
 * gradle recordPaparazziDebug → src/test/snapshots/images.
 * Les données sont des exemples.
 */
class CapturesTest {

    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6, theme = "Theme.MangaTranslator")

    private fun tuile(parent: LinearLayout, titre: String, premier: Boolean) {
        val v = LayoutInflater.from(paparazzi.context).inflate(R.layout.item_tuile, parent, false)
        v.findViewById<TextView>(R.id.initiale).apply {
            text = Bibliotheque.initiale(titre)
            setBackgroundColor(Bibliotheque.couleur(titre))
        }
        v.findViewById<TextView>(R.id.nom).text = titre
        if (!premier) (v.layoutParams as LinearLayout.LayoutParams).marginStart = 21
        parent.addView(v)
    }

    @Test
    fun accueil() {
        val racine = paparazzi.inflate<View>(R.layout.activity_main)
        racine.findViewById<TextView>(R.id.salutation).text = "Bonsoir"
        val grille = racine.findViewById<LinearLayout>(R.id.grille_favoris)
        for ((i, paire) in listOf(listOf("comix.to", "MangaDex"), listOf("Asura Scans", "Solo Leveling")).withIndex()) {
            val rangee = LinearLayout(paparazzi.context).apply { if (i > 0) setPadding(0, 21, 0, 0) }
            paire.forEachIndexed { j, t -> tuile(rangee, t, j == 0) }
            grille.addView(rangee)
        }
        val carte = racine.findViewById<android.view.ViewGroup>(R.id.carte_reprendre)
        val reprise = LayoutInflater.from(paparazzi.context).inflate(R.layout.item_reprendre, carte, false)
        reprise.findViewById<TextView>(R.id.initiale).apply { text = "C"; setBackgroundColor(Bibliotheque.couleur("comix.to")) }
        reprise.findViewById<TextView>(R.id.site).text = "comix.to"
        reprise.findViewById<TextView>(R.id.titre).text = "Trapped on a Remote Island with the Male Leads – Chapter 1"
        reprise.findViewById<TextView>(R.id.quand).text = "Ouvert il y a 5 min"
        carte.addView(reprise)
        val recents = racine.findViewById<LinearLayout>(R.id.liste_recents)
        for ((t, s) in listOf("Solo Leveling – Chapter 12" to "mangadex.org", "Omniscient Reader" to "asuracomic.net", "The Remarried Empress" to "comix.to")) {
            val v = LayoutInflater.from(paparazzi.context).inflate(R.layout.item_recent, recents, false)
            v.findViewById<TextView>(R.id.initiale).apply { text = Bibliotheque.initiale(s); setBackgroundColor(Bibliotheque.couleur(s)) }
            v.findViewById<TextView>(R.id.titre).text = t
            v.findViewById<TextView>(R.id.site).text = s
            recents.addView(v)
        }
        paparazzi.snapshot(racine)
    }

    @Test
    fun lecture() {
        val racine = paparazzi.inflate<View>(R.layout.activity_main)
        racine.findViewById<View>(R.id.ecran_accueil).visibility = View.GONE
        racine.findViewById<View>(R.id.ecran_lecture).visibility = View.VISIBLE
        racine.findViewById<TextView>(R.id.pilule_site).text = "comix.to"
        racine.findViewById<TextView>(R.id.pilule_titre).text = "Trapped on a Remote Island with the Male Leads – Chapter 1"
        racine.findViewById<TextView>(R.id.puce_etat).apply { visibility = View.VISIBLE; text = "Traduction DeepL · 8 / 12 images" }
        racine.findViewById<View>(R.id.basculer).visibility = View.VISIBLE
        paparazzi.snapshot(racine)
    }

    @Test
    fun reglages() {
        val racine = paparazzi.inflate<View>(R.layout.activity_reglages)
        racine.findViewById<TextView>(R.id.site_nom).text = "comix.to"
        racine.findViewById<TextView>(R.id.site_info).text = "Traduction activée sur ce site"
        racine.findViewById<TextView>(R.id.site_initiale).apply {
            text = "C"
            background.mutate().setTint(Bibliotheque.couleur("comix.to"))
        }
        racine.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.site_actif).isChecked = true
        racine.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.bloquer_pubs).isChecked = true
        racine.findViewById<android.widget.EditText>(R.id.serveur).setText(Stockage.SERVEUR_DEFAUT)
        racine.findViewById<android.widget.EditText>(R.id.token).setText("exemple-de-token")
        ElementsReglages.moteurs(racine.findViewById(R.id.moteurs), "deepl") {}
        ElementsReglages.polices(racine.findViewById(R.id.polices), Stockage.POLICE_COMIC) {}
        racine.findViewById<TextView>(R.id.resultat).apply {
            visibility = View.VISIBLE
            text = "✓ Serveur joignable (version 0.1.0)\n✓ Token accepté\n✓ DeepL : « Hello! How are you? » → « Bonjour ! Comment allez-vous ? »"
            setTextColor(0xFFB7F0C9.toInt())
            background = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.carte)?.mutate()?.apply { setTint(0xFF16241B.toInt()) }
        }
        paparazzi.snapshot(racine)
    }

    @Test
    fun favoris() {
        val racine = paparazzi.inflate<LinearLayout>(R.layout.feuille_favoris)
        val liste = racine.findViewById<LinearLayout>(R.id.liste)
        racine.findViewById<View>(R.id.vide).visibility = View.GONE
        for ((t, s) in listOf("comix.to" to "comix.to", "MangaDex" to "mangadex.org")) {
            val v = LayoutInflater.from(paparazzi.context).inflate(R.layout.ligne_favori, liste, false)
            v.findViewById<TextView>(R.id.initiale).apply {
                text = Bibliotheque.initiale(t)
                background.mutate().setTint(Bibliotheque.couleur(t))
            }
            v.findViewById<TextView>(R.id.titre).text = t
            v.findViewById<TextView>(R.id.site).text = s
            liste.addView(v)
        }
        paparazzi.snapshot(racine)
    }
}
