package kone.feature.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import dev.zacsweers.metrox.viewmodel.metroViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import java.io.IOException
import java.util.Locale

private const val MAX_STARS = 5

/**
 * The community's rating of one work: its average and how many people gave it, and the stars the account
 * signed in here gave it. It sits on the details screen and in a dialog over the reader, so it needs only
 * the three things the comment screen already identifies a work by.
 *
 * The server keeps a rating for an account, so nothing is shown to a signed-out reader beyond the way in.
 */
@Composable
fun CommunityRatingRow(
    title: String,
    cover: String?,
    key: String,
    onSignIn: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val viewModel = metroViewModel<CommunityRatingViewModel>()
    val state by viewModel.state.collectAsState()
    LaunchedEffect(title) { viewModel.load(title, cover, key) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        modifier = modifier.padding(horizontal = MaterialTheme.padding.medium),
    ) {
        val rating = state.rating
        if (rating.count > 0) {
            Column {
                Text(
                    text = String.format(Locale.ROOT, "%.1f", rating.average),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(MR.strings.community_ratings_count, rating.count),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (state.isSignedIn) {
            val mine = rating.mine?.toInt() ?: 0
            (1..MAX_STARS).forEach { star ->
                TextButton(onClick = { viewModel.rate(star) }) {
                    Text(
                        text = if (star <= mine) "★" else "☆",
                        style = MaterialTheme.typography.headlineSmall,
                        color = if (star <= mine) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        } else if (onSignIn != null) {
            TextButton(onClick = onSignIn) {
                Text(text = stringResource(MR.strings.community_sign_in_required))
            }
        }
    }
}

/** The same row over the reader, where there is no screen to navigate to. */
@Composable
fun CommunityRatingDialog(
    title: String,
    cover: String?,
    key: String,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = MaterialTheme.shapes.large, tonalElevation = 6.dp) {
            Column(modifier = Modifier.padding(vertical = MaterialTheme.padding.medium)) {
                Text(
                    text = stringResource(MR.strings.community_rate),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                )
                CommunityRatingRow(title = title, cover = cover, key = key, onSignIn = null)
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                ) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            }
        }
    }
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class CommunityRatingViewModel(
    private val api: CommunityApi,
) : ViewModel() {

    val state: StateFlow<State>
        field = MutableStateFlow(State())

    private var workId: String? = null

    fun load(title: String, cover: String?, key: String) {
        if (workId != null) return
        if (!api.isSignedIn) {
            state.update { it.copy(isSignedIn = false, isLoading = false) }
            return
        }
        val id = api.workIdOf(title)
        workId = id
        viewModelScope.launch {
            try {
                api.announce(id, title, cover, key)
                val rating = api.rating(id)
                state.update { it.copy(rating = rating, isSignedIn = true, isLoading = false) }
            } catch (e: IOException) {
                state.update { it.copy(isLoading = false, error = e.message.orEmpty()) }
            }
        }
    }

    fun rate(stars: Int) {
        val id = workId ?: return
        val current = state.value.rating.mine?.toInt()
        viewModelScope.launch {
            try {
                val rating = if (current == stars) api.clearRating(id) else api.setRating(id, stars)
                state.update { it.copy(rating = rating, error = null) }
            } catch (e: IOException) {
                state.update { it.copy(error = e.message.orEmpty()) }
            }
        }
    }

    data class State(
        val isLoading: Boolean = true,
        val isSignedIn: Boolean = false,
        val rating: Rating = Rating(),
        val error: String? = null,
    )
}
