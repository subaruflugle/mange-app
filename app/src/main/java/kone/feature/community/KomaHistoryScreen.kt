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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.AppBar
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import kone.core.navigation.CommunityAccountRoute
import kone.core.navigation.GlobalSearchRoute
import kone.core.navigation.LocalNavigator
import kone.core.navigation.MangaRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Reading history kept on the account, by either app: the work, the chapter and how far into it the read
 * got. A tap continues where the read stopped when this device can open that chapter, opens the work when it
 * has to fetch its chapters first, and searches for it only when no installed source can read it.
 */
@Composable
fun KomaHistoryScreen() {
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val viewModel = metroViewModel<KomaHistoryViewModel>()
    val state by viewModel.state.collectAsState()
    val dateFormat = DateFormat.getDateInstance(DateFormat.MEDIUM)

    LaunchedEffect(Unit) {
        viewModel.events.collectLatest { event ->
            when (event) {
                is KomaHistoryViewModel.Event.InChapter ->
                    context.startActivity(ReaderActivity.newIntent(context, event.mangaId, event.chapterId))
                is KomaHistoryViewModel.Event.AtWork -> navigator.push(MangaRoute(event.mangaId))
                is KomaHistoryViewModel.Event.AtSearch ->
                    navigator.push(GlobalSearchRoute(searchQuery = event.title))
            }
        }
    }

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
                        .clickable { viewModel.open(item) }
                        .padding(MaterialTheme.padding.medium),
                ) {
                    Text(text = item.title, style = MaterialTheme.typography.titleMedium)
                    // The chapter, how far into it the read got and when, on one line so it reads at a glance
                    Text(
                        text = historyMetaLine(
                            chapter = chapterText(
                                chapter = item.chapter,
                                numberTemplate = stringResource(MR.strings.community_history_chapter),
                                missing = stringResource(MR.strings.community_history_chapter_missing),
                            ),
                            progress = item.progressLabel(),
                            date = item.updatedAt?.let { dateFormat.format(Date(it)) },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                HorizontalDivider()
            }
        }
    }
}

/** The chapter as the app that read it names it: its number, or its title when it has no number. */
internal fun chapterText(chapter: HistoryChapter?, numberTemplate: String, missing: String): String {
    chapter?.number?.takeIf { it.isNotBlank() }?.let { return String.format(Locale.ROOT, numberTemplate, it) }
    chapter?.name?.takeIf { it.isNotBlank() }?.let { return it }
    // A record taken from a backup that carried no chapter rows knows only the other app's row id, which
    // names no chapter here, so the row says that rather than leaving the chapter out of it
    return missing
}

/**
 * What the row says under the title: the chapter, how far into it the read got and when. The percentage and
 * the date sit in their own left-to-right runs, so a right-to-left row cannot mirror their digits or sign.
 */
internal fun historyMetaLine(chapter: String, progress: String?, date: String?): String =
    listOfNotNull(chapter, progress?.asLeftToRightRun(), date?.withoutBidiMarks()?.asLeftToRightRun())
        .joinToString(SEPARATOR)

/** LRI … PDI: this run keeps its own left-to-right order inside a right-to-left line. */
internal fun String.asLeftToRightRun(): String = "$LEFT_TO_RIGHT_ISOLATE$this$POP_DIRECTIONAL_ISOLATE"

/** The marks a right-to-left date format puts between its digits, which reverse the date by themselves. */
internal fun String.withoutBidiMarks(): String = filterNot { it in BIDI_MARKS }

private const val SEPARATOR = " · "
private const val LEFT_TO_RIGHT_ISOLATE = "\u2066"
private const val POP_DIRECTIONAL_ISOLATE = "\u2069"
private val BIDI_MARKS = setOf('\u200e', '\u200f', '\u061c')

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
    private val readingPositions: ReadingPositions,
) : ViewModel() {

    val state: StateFlow<State>
        field = MutableStateFlow(State(isSignedIn = api.isSignedIn))

    private val _events: Channel<Event> = Channel(Channel.UNLIMITED)
    val events: Flow<Event> = _events.receiveAsFlow()

    /** Opens the position [record] names where this device can show it. */
    fun open(record: HistoryRecord) {
        viewModelScope.launch {
            when (val target = readingPositions.targetOf(record)) {
                is ReadingPositions.Target.InChapter ->
                    _events.send(Event.InChapter(target.chapter.mangaId, target.chapter.id))
                is ReadingPositions.Target.AtWork -> _events.send(Event.AtWork(target.mangaId))
                is ReadingPositions.Target.AtSearch -> _events.send(Event.AtSearch(target.title))
            }
        }
    }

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

    sealed interface Event {
        /** A chapter this device can read: open it at the page it was left on. */
        data class InChapter(val mangaId: Long, val chapterId: Long) : Event

        /** A work whose chapters this device has to fetch first. */
        data class AtWork(val mangaId: Long) : Event

        /** A work no installed source can read. */
        data class AtSearch(val title: String) : Event
    }
}
