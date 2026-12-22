package kone.feature.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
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
import kone.core.navigation.CommunityCommentsRoute
import kone.core.navigation.LocalNavigator
import kone.icons.materialsymbols.MaterialSymbols
import kone.icons.materialsymbols.rounded.Verified
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import java.io.IOException
import java.util.Locale

@Composable
fun CommunityCommentsScreen(route: CommunityCommentsRoute) {
    val navigator = LocalNavigator.current
    val viewModel = metroViewModel<CommunityCommentsViewModel>()
    val state by viewModel.state.collectAsState()
    var draft by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(route) { viewModel.load(route.title, route.cover, route.key) }

    Scaffold(
        topBar = {
            AppBar(
                title = route.title,
                navigateUp = navigator::pop,
            )
        },
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier.padding(paddingValues),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            item {
                RatingSection(
                    rating = state.rating,
                    isSignedIn = state.isSignedIn,
                    onRate = viewModel::rate,
                    onSignIn = { navigator.push(CommunityAccountRoute) },
                )
            }
            if (state.isSignedIn) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = MaterialTheme.padding.medium),
                    ) {
                        OutlinedTextField(
                            value = draft,
                            onValueChange = { draft = it },
                            label = { Text(text = stringResource(MR.strings.community_write_comment)) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = {
                                viewModel.post(draft)
                                draft = ""
                            },
                            enabled = draft.isNotBlank(),
                        ) {
                            Text(text = stringResource(MR.strings.community_post))
                        }
                    }
                }
            }
            state.error?.let {
                item {
                    Text(
                        text = it.ifEmpty { stringResource(MR.strings.community_error) },
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                    )
                }
            }
            if (state.comments.isEmpty() && !state.isLoading) {
                item {
                    Text(
                        text = stringResource(MR.strings.community_no_comments),
                        modifier = Modifier.padding(MaterialTheme.padding.medium),
                    )
                }
            }
            items(state.comments, key = { it.id }) { comment ->
                CommentItem(
                    comment = comment,
                    canVote = state.isSignedIn,
                    onVote = { viewModel.vote(comment, it) },
                    onDelete = { viewModel.delete(comment) },
                )
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun RatingSection(
    rating: Rating,
    isSignedIn: Boolean,
    onRate: (Int) -> Unit,
    onSignIn: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
        modifier = Modifier.padding(MaterialTheme.padding.medium),
    ) {
        if (rating.count > 0) {
            Text(
                text = stringResource(
                    MR.strings.community_ratings_summary,
                    String.format(Locale.ROOT, "%.1f", rating.average),
                    rating.count,
                ),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        if (isSignedIn) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val mine = rating.mine?.toInt() ?: 0
                (1..MAX_STARS).forEach { star ->
                    TextButton(onClick = { onRate(star) }) {
                        Text(text = if (star <= mine) "★" else "☆", style = MaterialTheme.typography.headlineSmall)
                    }
                }
            }
        } else {
            TextButton(onClick = onSignIn) {
                Text(text = stringResource(MR.strings.community_sign_in_required))
            }
        }
    }
}

@Composable
private fun CommentItem(
    comment: Comment,
    canVote: Boolean,
    onVote: (Int) -> Unit,
    onDelete: () -> Unit,
) {
    Column(modifier = Modifier.padding(MaterialTheme.padding.medium)) {
        val badgeColor = badgeColor(comment.badge)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = comment.author,
                style = MaterialTheme.typography.labelLarge,
                color = badgeColor ?: Color.Unspecified,
            )
            if (badgeColor != null) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Verified,
                    contentDescription = badgeDescription(comment.badge),
                    tint = badgeColor,
                    modifier = Modifier
                        .padding(start = 4.dp)
                        .size(14.dp),
                )
            }
        }
        Text(text = comment.body)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onVote(if (comment.myVote == 1) 0 else 1) }, enabled = canVote) {
                Text(text = "▲")
            }
            Text(text = comment.score.toInt().toString())
            TextButton(onClick = { onVote(if (comment.myVote == -1) 0 else -1) }, enabled = canVote) {
                Text(text = "▼")
            }
            if (comment.isMine) {
                TextButton(onClick = onDelete) {
                    Text(text = stringResource(MR.strings.community_delete))
                }
            }
        }
    }
}

/** The colour a name carries by plan: the admin in red, yearly Pro in amber, monthly Pro in green. */
private fun badgeColor(badge: String?): Color? = when (badge) {
    "admin" -> Color(0xFFE53935)
    "yearly" -> Color(0xFFFFB300)
    "monthly" -> Color(0xFF43A047)
    else -> null
}

/** What the verified mark next to a name means, for a screen reader. */
@Composable
private fun badgeDescription(badge: String?): String? = when (badge) {
    "admin" -> stringResource(MR.strings.community_plan_admin)
    "yearly" -> stringResource(MR.strings.community_plan_yearly)
    "monthly" -> stringResource(MR.strings.community_plan_monthly)
    else -> null
}

private const val MAX_STARS = 5
private const val PAGE_SIZE = 30

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class CommunityCommentsViewModel(
    private val api: CommunityApi,
) : ViewModel() {

    val state: StateFlow<State>
        field = MutableStateFlow(State(isSignedIn = api.isSignedIn))

    private var workId: String? = null
    private var announced: Work? = null

    init {
        viewModelScope.launch {
            api.username.collect { name ->
                val signedIn = name.isNotEmpty()
                state.update { it.copy(isSignedIn = signedIn) }
                if (signedIn) announced?.let { fetch(it) }
            }
        }
    }

    /** The server only answers signed-in users, so nothing is fetched until there is an account. */
    fun load(title: String, cover: String?, key: String) {
        if (workId != null) return
        val work = Work(api.workIdOf(title), title, cover, key)
        workId = work.id
        announced = work
        if (api.isSignedIn) {
            viewModelScope.launch { fetch(work) }
        } else {
            state.update { it.copy(isLoading = false) }
        }
    }

    private suspend fun fetch(work: Work) {
        attempt {
            api.announce(work.id, work.title, work.cover, work.key)
            val rating = api.rating(work.id)
            val page = api.comments(work.id, PAGE_SIZE, 0)
            state.update { it.copy(isLoading = false, rating = rating, comments = page.comments) }
        }
    }

    fun rate(stars: Int) = withWork { id ->
        val current = state.value.rating.mine?.toInt()
        val rating = if (current == stars) api.clearRating(id) else api.setRating(id, stars)
        state.update { it.copy(rating = rating) }
    }

    fun post(body: String) = withWork { id ->
        val comment = api.postComment(id, body.trim())
        state.update { it.copy(comments = listOf(comment) + it.comments) }
    }

    fun vote(comment: Comment, value: Int) = withWork {
        val updated = api.voteComment(comment.id, value)
        state.update { old -> old.copy(comments = old.comments.map { if (it.id == updated.id) updated else it }) }
    }

    fun delete(comment: Comment) = withWork {
        api.deleteComment(comment.id)
        state.update { old -> old.copy(comments = old.comments.filterNot { it.id == comment.id }) }
    }

    private fun withWork(block: suspend (String) -> Unit) {
        val id = workId ?: return
        viewModelScope.launch { attempt { block(id) } }
    }

    private suspend fun attempt(block: suspend () -> Unit) {
        try {
            block()
            state.update { it.copy(error = null) }
        } catch (e: IOException) {
            state.update { it.copy(isLoading = false, error = e.message.orEmpty()) }
        }
    }

    private class Work(val id: String, val title: String, val cover: String?, val key: String)

    data class State(
        val isSignedIn: Boolean,
        val isLoading: Boolean = true,
        val rating: Rating = Rating(),
        val comments: List<Comment> = emptyList(),
        val error: String? = null,
    )
}
