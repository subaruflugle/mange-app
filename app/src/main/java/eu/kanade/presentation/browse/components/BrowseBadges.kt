package eu.kanade.presentation.browse.components

import androidx.compose.runtime.Composable
import kone.icons.materialsymbols.MaterialSymbols
import kone.icons.materialsymbols.rounded.CollectionsBookmark
import tachiyomi.presentation.core.components.Badge

@Composable
internal fun InLibraryBadge(enabled: Boolean) {
    if (enabled) {
        Badge(
            imageVector = MaterialSymbols.Rounded.CollectionsBookmark,
        )
    }
}
