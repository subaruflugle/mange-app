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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.R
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
    visible: Boolean,
    on: Boolean,
    progress: TranslationController.Progress?,
    pages: Int,
    message: TranslationController.Message?,
    language: String,
    onToggle: () -> Unit,
    onLanguage: (String) -> Unit,
    onDismissMessage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!visible) return

    var picking by remember { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxSize()) {
        Surface(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 16.dp, bottom = 56.dp)
                .size(56.dp)
                .combinedClickable(onClick = onToggle, onLongClick = { picking = true }),
            shape = CircleShape,
            color = if (on) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.surface.copy(
                    alpha = 0.94f,
                )
            },
            contentColor = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
            tonalElevation = 3.dp,
            shadowElevation = 6.dp,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(R.drawable.ic_translate),
                    contentDescription = stringResource(MR.strings.translate),
                    modifier = Modifier.size(26.dp),
                )
            }
        }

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
                    CircularProgressIndicator(modifier = Modifier.size(52.dp), strokeWidth = 4.dp)
                    Spacer(Modifier.size(16.dp))
                    Text(
                        text = if (pages > 0) {
                            stringResource(MR.strings.translate_working, progress.number, pages)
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

        if (message != null) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 24.dp)
                    .fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                tonalElevation = 4.dp,
                onClick = onDismissMessage,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(message.text),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = stringResource(MR.strings.action_ok),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }

    if (picking) {
        ModalBottomSheet(
            onDismissRequest = { picking = false },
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
                                    picking = false
                                },
                                onLongClick = {},
                            )
                            .padding(horizontal = 24.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        RadioButton(selected = code == language, onClick = {
                            onLanguage(code)
                            picking = false
                        })
                        Text(text = name, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}

/** The reason a translation could not be made, as the sentence the reader shows. */
private val TranslationController.Message.text: StringResource
    get() = when (this) {
        TranslationController.Message.SubscribersOnly -> MR.strings.translate_subscribers_only
        TranslationController.Message.OutOfPages -> MR.strings.translate_out_of_pages
        TranslationController.Message.SignIn -> MR.strings.translate_sign_in
        TranslationController.Message.Unavailable -> MR.strings.translate_unavailable
    }
