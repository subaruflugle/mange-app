package eu.kanade.presentation.reader

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kone.feature.translate.TranslationController
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** The languages the translation can be written in, each in its own name. */
private val languages = listOf(
    "ar" to "العربية",
    "en" to "English",
    "fr" to "Français",
    "es" to "Español",
    "tr" to "Türkçe",
    "id" to "Indonesia",
    "pt" to "Português",
    "ru" to "Русский",
    "de" to "Deutsch",
    "fa" to "فارسی",
    "ur" to "اردو",
    "hi" to "हिन्दी",
)

/**
 * The translate button over the page, the work it is doing, and the language it writes in.
 *
 * A press turns translation on for the chapter and translates the page in view; a press while it is on puts
 * the page back as it was, without translating anything again. A long press picks the language.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ReaderTranslateOverlay(
    showLanguages: Boolean,
    onDismissLanguages: () -> Unit,
    visible: Boolean,
    on: Boolean,
    progress: TranslationController.Progress?,
    pages: Int,
    language: String,
    onToggle: () -> Unit,
    onLanguage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!visible) return

    Box(modifier = modifier.fillMaxSize()) {
        if (on && progress != null) {
            Surface(
                modifier = Modifier.align(Alignment.Center).width(264.dp),
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
                tonalElevation = 6.dp,
                shadowElevation = 12.dp,
            ) {
                Column(
                    modifier = Modifier.padding(vertical = 22.dp, horizontal = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val total = maxOf(pages, progress.number)
                    val share = if (total > 0) progress.number.toFloat() / total else 0f
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        LinearProgressIndicator(
                            progress = { share.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .weight(1f)
                                .height(10.dp),
                            strokeCap = StrokeCap.Round,
                        )
                        Text(
                            text = "${(share * 100).toInt()}٪",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    Spacer(Modifier.size(14.dp))
                    Text(
                        text = if (total > 0) {
                            stringResource(MR.strings.translate_working, progress.number, total)
                        } else {
                            stringResource(MR.strings.translate_working_page, progress.number)
                        },
                        style = MaterialTheme.typography.titleSmall,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(
                        text = stringResource(MR.strings.translate_working_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }

    if (showLanguages) {
        ModalBottomSheet(
            onDismissRequest = onDismissLanguages,
            sheetState = rememberModalBottomSheetState(),
        ) {
            Column(modifier = Modifier.padding(bottom = 16.dp)) {
                Text(
                    text = stringResource(MR.strings.translate_language_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp),
                )
                Text(
                    text = stringResource(MR.strings.translate_language_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 8.dp),
                )
                languages.forEach { (code, name) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = {
                                    onLanguage(code)
                                    onDismissLanguages()
                                },
                                onLongClick = {},
                            )
                            .padding(horizontal = 24.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        RadioButton(selected = code == language, onClick = {
                            onLanguage(code)
                            onDismissLanguages()
                        })
                        Text(text = name, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}
