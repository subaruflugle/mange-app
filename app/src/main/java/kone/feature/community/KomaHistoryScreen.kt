package kone.feature.community

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.AppBar
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kone.core.navigation.CommunityAccountRoute
import kone.core.navigation.GlobalSearchRoute
import kone.core.navigation.LocalNavigator
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import java.io.IOException
import java.text.DateFormat
import java.util.Date

/** Reading history saved by the Koma app on the same account; a tap searches the title across the sources. */
@Composable
fun KomaHistoryScreen() {
    val navigator = LocalNavigator.current
    val viewModel = metroViewModel<KomaHistoryViewModel>()
    val state by viewModel.state.collectAsState()
    val dateFormat = DateFormat.getDateInstance(DateFormat.MEDIUM)

    Scaffold(
        topBar = {
            AppBar(
                title = stringResource(MR.strings.community_koma_history),
                navigateUp = navigator::pop,
            )
        },
    ) { paddingValues ->
        if (!state.isSignedIn) {
            Column(modifier = Modifier.padding(paddingValues).padding(MaterialTheme.padding.medium)) {
                TextButton(onClick = { navigator.push(CommunityAccountRoute) }) {
                    Text(text = stringResource(MR.strings.community_sign_in_required))
                }
            }
            return@Scaffold
        }
        LazyColumn(modifier = Modifier.padding(paddingValues)) {
            state.error?.let {
                item {
                    Text(
                        text = it.ifEmpty { stringResource(MR.strings.community_error) },
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(MaterialTheme.padding.medium),
                    )
                }
            }
            itemsIndexed(state.items) { _, item ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { navigator.push(GlobalSearchRoute(searchQuery = item.manga.title)) }
                        .padding(MaterialTheme.padding.medium),
                ) {
                    Text(text = item.manga.title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = dateFormat.format(Date(item.updatedAt)),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                HorizontalDivider()
            }
        }
    }
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class KomaHistoryViewModel(
    private val api: CommunityApi,
) : ViewModel() {

    val state: StateFlow<State>
        field = MutableStateFlow(State(isSignedIn = api.isSignedIn))

    init {
        viewModelScope.launch {
            api.username.collect { name ->
                val signedIn = name.isNotEmpty()
                state.update { it.copy(isSignedIn = signedIn) }
                if (signedIn) load()
            }
        }
    }

    private suspend fun load() {
        try {
            val items = api.komaHistory()
            state.update { it.copy(items = items, error = null) }
        } catch (e: IOException) {
            state.update { it.copy(error = e.message.orEmpty()) }
        }
    }

    data class State(
        val isSignedIn: Boolean,
        val items: List<KomaHistoryItem> = emptyList(),
        val error: String? = null,
    )
}
