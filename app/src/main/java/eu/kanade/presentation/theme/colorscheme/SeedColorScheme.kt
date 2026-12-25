package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color

/**
 * The palette drawn from a colour the person picked.
 *
 * It goes through the same Expressive generation Koma uses for its own seed colour, so one colour gives the
 * same look in both apps instead of two looks that nearly match.
 */
internal class SeedColorScheme(seed: Int) : BaseColorScheme() {

    private val color = Color(seed)

    override val lightScheme: ColorScheme = MonetCompatColorScheme.generateColorSchemeFromSeed(color, dark = false)

    override val darkScheme: ColorScheme = MonetCompatColorScheme.generateColorSchemeFromSeed(color, dark = true)
}
