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
import kone.core.navigation.CommunityAccountRoute
import kone.core.navigation.GlobalSearchRoute
import kone.core.navigation.LocalNavigator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import java.text.DateFormat
import java.util.Date

/**
 * Reading history kept on the account, by either app: the work, the chapter and how far into it the read
 * got. A tap searches the title across the sources.
 */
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
                    Text(text = stringResource(MR.strings.community_history_sign_in))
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
            if (state.items.isEmpty() && state.error == null) {
                item {
                    Text(
                        text = stringResource(MR.strings.community_history_empty),
                        modifier = Modifier.padding(MaterialTheme.padding.medium),
                    )
                }
            }
            itemsIndexed(state.items) { _, item ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { navigator.push(GlobalSearchRoute(searchQuery = item.title)) }
                        .padding(MaterialTheme.padding.medium),
                ) {
                    Text(text = item.title, style = MaterialTheme.typography.titleMedium)
                    item.chapterLabel()?.let {
                        Text(text = it, style = MaterialTheme.typography.bodyMedium)
                    }
                    item.progressLabel()?.let {
                        Text(text = it, style = MaterialTheme.typography.bodySmall)
                    }
                    item.updatedAt?.let {
                        Text(
                            text = dateFormat.format(Date(it)),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

/** The chapter as the app that read it names it: its title, or its number when it has no title. */
@Composable
private fun HistoryRecord.chapterLabel(): String? {
    val chapter = chapter ?: return null
    chapter.name?.takeIf { it.isNotBlank() }?.let { return it }
    chapter.number?.takeIf { it.isNotBlank() }?.let { return stringResource(MR.strings.community_history_number, it) }
    return null
}

/** How far into the chapter the read got, when the account knows. */
@Composable
private fun HistoryRecord.progressLabel(): String? {
    val page = page
    val pages = pages
    if (page != null && pages != null && pages > 0) {
        return stringResource(MR.strings.community_history_page, page + 1, pages)
    }
    val fraction = percent ?: page?.let { p -> pages?.takeIf { it > 0 }?.let { p.toDouble() / it } }
    return fraction?.let { stringResource(MR.strings.community_history_percent, (it * 100).toInt()) }
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class KomaHistoryViewModel(
    private val api: CommunityApi,
    private val historySync: HistorySync,
    private val komaHistoryMigration: KomaHistoryMigration,
    private val komaImport: KomaBackupImport,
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
            // What Koma read is only inside its backup: it becomes account history before the records show,
            // and the library and shelves it carried come over at the same time
            runCatching { komaHistoryMigration.migrate() }
            runCatching { komaImport.import() }
            val records = api.allHistory()
            // What the other app read belongs in this device's history too
            runCatching { historySync.import(records.map(historySync::fromAccount)) }
            state.update { it.copy(items = records, error = null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            state.update { it.copy(error = e.message.orEmpty()) }
        }
    }

    data class State(
        val isSignedIn: Boolean,
        val items: List<HistoryRecord> = emptyList(),
        val error: String? = null,
    )
}
