package eu.kanade.presentation.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * The colours kone offers for the app, the same list Koma offers, so one app can be made to look like the other.
 *
 * 0 is not in the list: it is the default, drawn as a sweep of colours, and it means "use the theme's own
 * colours" rather than a colour of the person's choosing.
 */
internal val SEED_COLORS: List<Int> = listOf(
    0xFFF44336.toInt(), 0xFFE91E63.toInt(), 0xFFFF4081.toInt(), 0xFF9C27B0.toInt(),
    0xFF673AB7.toInt(), 0xFF7C4DFF.toInt(), 0xFF3F51B5.toInt(), 0xFF2196F3.toInt(),
    0xFF03A9F4.toInt(), 0xFF00BCD4.toInt(), 0xFF009688.toInt(), 0xFF1DE9B6.toInt(),
    0xFF4CAF50.toInt(), 0xFF8BC34A.toInt(), 0xFFCDDC39.toInt(), 0xFFFFEB3B.toInt(),
    0xFFFFC107.toInt(), 0xFFFF9800.toInt(), 0xFFFF5722.toInt(), 0xFF795548.toInt(),
    0xFF9E9E9E.toInt(), 0xFF607D8B.toInt(), 0xFFB71C1C.toInt(), 0xFF880E4F.toInt(),
    0xFF4A148C.toInt(), 0xFF1A237E.toInt(), 0xFF0D47A1.toInt(), 0xFF006064.toInt(),
    0xFF1B5E20.toInt(), 0xFF827717.toInt(), 0xFFE65100.toInt(), 0xFF3E2723.toInt(),
    0xFFFFAB91.toInt(), 0xFFF8BBD0.toInt(), 0xFFB39DDB.toInt(), 0xFF90CAF9.toInt(),
    0xFF80DEEA.toInt(), 0xFFA5D6A7.toInt(), 0xFFFFF59D.toInt(), 0xFFFFCC80.toInt(),
)

/** The five colours the default swatch is drawn from, the same ones Koma's default swatch uses. */
private val DEFAULT_SWEEP = listOf(
    Color(0xFFF44336),
    Color(0xFFFFEB3B),
    Color(0xFF4CAF50),
    Color(0xFF2196F3),
    Color(0xFF9C27B0),
)

private fun brushFor(seed: Int): Brush = if (seed == 0) {
    Brush.sweepGradient(DEFAULT_SWEEP)
} else {
    SolidColor(Color(seed))
}

/** The swatch shown on the settings row: the colour in use, or the sweep when the theme's own colours are. */
@Composable
fun SeedColorSwatch(
    seed: Int,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .padding(end = 16.dp)
            .size(28.dp)
            .clip(CircleShape)
            .background(brushFor(seed))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
    )
}

/**
 * The palette, one circle per colour, with the one in use marked.
 *
 * A plain grid of rows rather than a lazy one: there are 41 circles, and a scrolling component inside a dialog
 * is measured without a height to scroll in.
 */
@Composable
fun SeedColorDialog(
    current: Int,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val all = listOf(0) + SEED_COLORS
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(MR.strings.pref_theme_seed_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                all.chunked(5).forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        row.forEach { seed ->
                            Swatch(
                                seed = seed,
                                selected = current == seed,
                                onClick = { onPick(seed) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        // keep the circles the same size when the last row is short
                        repeat(5 - row.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(MR.strings.pref_theme_seed_cancel))
            }
        },
    )
}

@Composable
private fun Swatch(
    seed: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(CircleShape)
            .background(brushFor(seed))
            .border(
                width = if (selected) 3.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant,
                shape = CircleShape,
            )
            .clickable(onClick = onClick),
    )
}
