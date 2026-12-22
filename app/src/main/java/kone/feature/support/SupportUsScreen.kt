package kone.feature.support

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import kone.core.navigation.LocalNavigator
import kone.icons.materialsymbols.MaterialSymbols
import kone.icons.materialsymbols.automirroredrounded.OpenInNew
import tachiyomi.core.common.Constants
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun SupportUsScreen() {
    val navigator = LocalNavigator.current
    val uriHandler = LocalUriHandler.current

    Scaffold(
        topBar = {
            AppBar(
                title = stringResource(MR.strings.label_support_us),
                navigateUp = navigator::pop,
            )
        },
    ) { paddingValues ->
        Column(
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(
                remember(paddingValues) {
                    object : PaddingValues {
                        override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp {
                            return paddingValues.calculateLeftPadding(layoutDirection) +
                                MaterialTheme.padding.medium
                        }

                        override fun calculateTopPadding(): Dp {
                            return 0.dp
                        }

                        override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp {
                            return paddingValues.calculateRightPadding(layoutDirection) +
                                MaterialTheme.padding.medium
                        }

                        override fun calculateBottomPadding(): Dp {
                            return 0.dp
                        }
                    }
                },
            ),
        ) {
            Spacer(modifier = Modifier.height(paddingValues.calculateTopPadding()))

            SupportItem(
                icon = MaterialSymbols.AutoMirroredRounded.OpenInNew,
                title = stringResource(MR.strings.community_whatsapp),
                onClick = { uriHandler.openUri(Constants.URL_WHATSAPP) },
            )

            Spacer(modifier = Modifier.height(paddingValues.calculateBottomPadding()))
        }
    }
}

@Composable
private fun SupportItem(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
) {
    Card {
        TextPreferenceWidget(
            title = title,
            icon = icon,
            widget = {
                Icon(
                    imageVector = MaterialSymbols.AutoMirroredRounded.OpenInNew,
                    contentDescription = null,
                )
            },
            onPreferenceClick = onClick,
        )
    }
}
