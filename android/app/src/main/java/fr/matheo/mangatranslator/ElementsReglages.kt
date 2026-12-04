package fr.matheo.mangatranslator

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import kotlin.math.roundToInt

/**
 * Éléments de l'écran de réglages construits par le code (séparés de l'activité
 * pour que les captures du design puissent les dessiner aussi).
 */
object ElementsReglages {

    private val ETATS = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())

    /** Sélecteur DeepL / Google : deux boutons collés, celui choisi en ambre. */
    fun moteurs(groupe: MaterialButtonToggleGroup, actuel: String, surChoix: (String) -> Unit) {
        val c = groupe.context
        val noms = mapOf("deepl" to "DeepL", "chrome" to "Google hors ligne")
        val ambre = ContextCompat.getColor(c, R.color.ambre)
        val fond = ContextCompat.getColor(c, R.color.fond)
        val blanc = ContextCompat.getColor(c, R.color.texte)
        val carte = ContextCompat.getColor(c, R.color.carte)
        for (cle in Stockage.MOTEURS.keys) {
            val b = MaterialButton(c, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                id = View.generateViewId()
                text = noms[cle] ?: cle
                tag = cle
                isAllCaps = false
                typeface = ResourcesPoppins.demiGras(c)
                textSize = 14f
                backgroundTintList = ColorStateList(ETATS, intArrayOf(ambre, carte))
                setTextColor(ColorStateList(ETATS, intArrayOf(fond, blanc)))
                strokeWidth = 0
                insetTop = 0
                insetBottom = 0
                minHeight = (48 * c.resources.displayMetrics.density).roundToInt()
            }
            groupe.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (cle == actuel) groupe.check(b.id)
        }
        groupe.addOnButtonCheckedListener { g, id, coche ->
            if (!coche) return@addOnButtonCheckedListener
            (g.findViewById<View>(id)?.tag as? String)?.takeIf { it != actuel }?.let(surChoix)
        }
    }

    /** Pastilles des polices, chacune écrite dans sa police ; la choisie en blanc. */
    fun polices(groupe: ChipGroup, actuelle: String, surChoix: (String) -> Unit) {
        val c = groupe.context
        val blanc = ContextCompat.getColor(c, R.color.texte)
        val fond = ContextCompat.getColor(c, R.color.fond)
        val bordure = ContextCompat.getColor(c, R.color.bordure)
        val dp = c.resources.displayMetrics.density
        for ((cle, nom) in Stockage.POLICES) {
            groupe.addView(Chip(c).apply {
                id = View.generateViewId()
                text = nom.substringBefore(" (")
                tag = cle
                isCheckable = true
                isCheckedIconVisible = false
                typeface = if (cle == Stockage.POLICE_COMIC) Typeface.createFromAsset(c.assets, Stockage.FICHIER_COMIC)
                else Typeface.create(cle, Typeface.NORMAL)
                textSize = 14f
                chipBackgroundColor = ColorStateList(ETATS, intArrayOf(blanc, Color.TRANSPARENT))
                setTextColor(ColorStateList(ETATS, intArrayOf(fond, blanc)))
                chipStrokeColor = ColorStateList(ETATS, intArrayOf(blanc, bordure))
                chipStrokeWidth = dp
                chipMinHeight = 40 * dp
                isChecked = cle == actuelle
            })
        }
        groupe.setOnCheckedStateChangeListener { g, ids ->
            ids.firstOrNull()?.let { g.findViewById<View>(it)?.tag as? String }?.let(surChoix)
        }
    }
}
