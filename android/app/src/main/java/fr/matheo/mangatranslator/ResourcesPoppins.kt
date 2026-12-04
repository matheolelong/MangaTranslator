package fr.matheo.mangatranslator

import android.content.Context
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat

/** Accès aux graisses de Poppins pour les vues créées par le code. */
object ResourcesPoppins {
    fun moyenne(c: Context): Typeface? = ResourcesCompat.getFont(c, R.font.poppins_medium)
    fun demiGras(c: Context): Typeface? = ResourcesCompat.getFont(c, R.font.poppins_semibold)
}
