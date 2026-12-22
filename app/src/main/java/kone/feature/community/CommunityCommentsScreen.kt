package kone.feature.community

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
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
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Locale

@Composable
fun CommunityCommentsScreen(route: CommunityCommentsRoute) {
    val navigator = LocalNavigator.current
    val viewModel = metroViewModel<CommunityCommentsViewModel>()
    val state by viewModel.state.collectAsState()
    var draft by rememberSaveable { mutableStateOf("") }
    // Spoilers this reader asked to see. Kept for the visit only, like a thread that reloads.
    val revealed = remember { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(route) { viewModel.load(route.title, route.cover, route.key) }

    Scaffold(
        topBar = {
            AppBar(
                title = route.title,
                subtitle = if (state.isSignedIn && state.total > 0) {
                    stringResource(MR.strings.community_comments_count, state.total)
                } else {
                    null
                },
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
                    SortRow(sort = state.sort, onSort = viewModel::setSort)
                }
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = MaterialTheme.padding.medium),
                    ) {
                        state.replyTo?.let { parent ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = stringResource(MR.strings.community_replying_to, parent.author),
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = viewModel::cancelReply) {
                                    Text(text = stringResource(MR.strings.action_cancel))
                                }
                            }
                        }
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
                    avatarUrl = viewModel.avatarUrl(comment),
                    revealed = revealed[comment.id] == true,
                    onReveal = { revealed[comment.id] = true },
                    onVote = { viewModel.vote(comment, it) },
                    onReply = { viewModel.reply(comment) },
                    onDelete = { viewModel.delete(comment) },
                )
                HorizontalDivider()
            }
            if (state.comments.count { it.depth == 0 } < state.total) {
                item {
                    LoadMore(isLoading = state.isLoadingMore, onLoadMore = viewModel::loadMore)
                }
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

/** Which comments come first: the ones with the most support, or the newest. */
@Composable
private fun SortRow(sort: CommentSort, onSort: (CommentSort) -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
    ) {
        FilterChip(
            selected = sort == CommentSort.Top,
            onClick = { onSort(CommentSort.Top) },
            label = { Text(text = stringResource(MR.strings.community_comments_sort_top)) },
        )
        FilterChip(
            selected = sort == CommentSort.New,
            onClick = { onSort(CommentSort.New) },
            label = { Text(text = stringResource(MR.strings.community_comments_sort_new)) },
        )
    }
}

@Composable
private fun LoadMore(isLoading: Boolean, onLoadMore: () -> Unit) {
    TextButton(
        onClick = onLoadMore,
        enabled = !isLoading,
        modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
    ) {
        Text(text = stringResource(MR.strings.community_load_more))
    }
}

@Composable
private fun CommentItem(
    comment: Comment,
    canVote: Boolean,
    avatarUrl: String?,
    revealed: Boolean,
    onReveal: () -> Unit,
    onVote: (Int) -> Unit,
    onReply: () -> Unit,
    onDelete: () -> Unit,
) {
    val nameColor = badgeColor(comment.badge)
    Column(
        modifier = Modifier
            .padding(MaterialTheme.padding.medium)
            // Replies are indented once, not again per level: a column of one word is not a thread.
            .padding(start = if (comment.depth > 0) replyIndent else 0.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (avatarUrl != null && !comment.deleted) {
                AsyncImage(
                    model = avatarUrl,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(end = MaterialTheme.padding.small)
                        .size(avatarSize)
                        .clip(CircleShape),
                )
            }
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = comment.author,
                        style = MaterialTheme.typography.labelLarge,
                        color = nameColor ?: Color.Unspecified,
                    )
                    if (nameColor != null && !comment.deleted) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Verified,
                            contentDescription = badgeDescription(comment.badge),
                            tint = nameColor,
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .size(14.dp),
                        )
                    }
                }
                Text(
                    text = relativeTime(comment.createdAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (comment.deleted) {
            Text(
                text = stringResource(MR.strings.community_comment_deleted),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }
        if (comment.isSpoiler && !revealed) {
            TextButton(onClick = onReveal) {
                Text(text = stringResource(MR.strings.community_comment_spoiler_hidden))
            }
        } else {
            Text(text = comment.body)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!comment.isMine) {
                TextButton(onClick = { onVote(if (comment.myVote == 1) 0 else 1) }, enabled = canVote) {
                    Text(text = "▲ ${comment.up}")
                }
                TextButton(onClick = { onVote(if (comment.myVote == -1) 0 else -1) }, enabled = canVote) {
                    Text(text = "▼ ${comment.down}")
                }
            }
            if (canVote) {
                TextButton(onClick = onReply) {
                    Text(text = stringResource(MR.strings.community_reply))
                }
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

/** When a comment was written, as "5 minutes ago", and nothing at all when the server sent no date. */
private fun relativeTime(createdAt: String): String = try {
    DateUtils.getRelativeTimeSpanString(
        Instant.parse(createdAt).toEpochMilli(),
        System.currentTimeMillis(),
        DateUtils.MINUTE_IN_MILLIS,
    ).toString()
} catch (_: DateTimeParseException) {
    ""
}

/** Puts a reply under the comment it answers, after the replies already there. */
private fun List<Comment>.withReply(reply: Comment): List<Comment> {
    val parentId = reply.parentId ?: return listOf(reply) + this
    val at = indexOfLast { it.id == parentId || it.parentId == parentId }
    if (at == -1) return this + reply
    return toMutableList().apply { add(at + 1, reply) }
}

private val replyIndent = 24.dp
private val avatarSize = 32.dp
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

    /** The commenter's picture, when the account has one. */
    fun avatarUrl(comment: Comment): String? = api.avatarUrl(comment.username, comment.avatarVersion)

    /** The server only answers signed-in users, so nothing is fetched until there is an account. */
    fun load(title: String, cover: String?, key: String) {
        if (workId != null) return
        val work = Work(api.workIdOf(title), title, cover, key)
        workId = work.id
        announced = work
        if (api.isSignedIn) {
            viewModelScope.launch { attempt { fetch(work) } }
        } else {
            state.update { it.copy(isLoading = false) }
        }
    }

    fun setSort(sort: CommentSort) {
        if (state.value.sort == sort) return
        val work = announced ?: return
        state.update { it.copy(sort = sort, comments = emptyList(), total = 0, replyTo = null) }
        viewModelScope.launch { attempt { fetchPage(work, sort, 0, replace = true) } }
    }

    /** The next page of comments; the server pages the comments that start a thread, replies come with them. */
    fun loadMore() {
        val work = announced ?: return
        val current = state.value
        if (current.isLoadingMore) return
        val offset = current.comments.count { it.depth == 0 }
        if (offset >= current.total) return
        state.update { it.copy(isLoadingMore = true) }
        viewModelScope.launch { attempt { fetchPage(work, current.sort, offset, replace = false) } }
    }

    fun reply(comment: Comment) = state.update { it.copy(replyTo = comment) }

    fun cancelReply() = state.update { it.copy(replyTo = null) }

    fun rate(stars: Int) = withWork { id ->
        val current = state.value.rating.mine?.toInt()
        val rating = if (current == stars) api.clearRating(id) else api.setRating(id, stars)
        state.update { it.copy(rating = rating) }
    }

    fun post(body: String) = withWork { id ->
        val parent = state.value.replyTo
        val comment = api.postComment(id, body.trim(), parent?.id)
        state.update { old ->
            old.copy(
                comments = old.comments.withReply(comment),
                total = if (parent == null) old.total + 1 else old.total,
                replyTo = null,
            )
        }
    }

    fun vote(comment: Comment, value: Int) = withWork {
        val updated = api.voteComment(comment.id, value)
        state.update { old -> old.copy(comments = old.comments.map { if (it.id == updated.id) updated else it }) }
    }

    fun delete(comment: Comment) = withWork {
        api.deleteComment(comment.id)
        state.update { old -> old.copy(comments = old.comments.filterNot { it.id == comment.id }) }
    }

    private suspend fun fetch(work: Work) {
        api.announce(work.id, work.title, work.cover, work.key)
        val rating = api.rating(work.id)
        state.update { it.copy(rating = rating) }
        fetchPage(work, state.value.sort, 0, replace = true)
    }

    private suspend fun fetchPage(work: Work, sort: CommentSort, offset: Int, replace: Boolean) {
        val page = api.comments(work.id, sort, PAGE_SIZE, offset)
        state.update { old ->
            val comments = if (replace) {
                page.comments
            } else {
                // A reply that came with an earlier page must not appear twice.
                val known = old.comments.mapTo(HashSet()) { it.id }
                old.comments + page.comments.filterNot { it.id in known }
            }
            old.copy(isLoading = false, isLoadingMore = false, comments = comments, total = page.total)
        }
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
            state.update { it.copy(isLoading = false, isLoadingMore = false, error = e.message.orEmpty()) }
        }
    }

    private class Work(val id: String, val title: String, val cover: String?, val key: String)

    data class State(
        val isSignedIn: Boolean,
        val isLoading: Boolean = true,
        val isLoadingMore: Boolean = false,
        val rating: Rating = Rating(),
        val comments: List<Comment> = emptyList(),
        val total: Int = 0,
        val sort: CommentSort = CommentSort.Top,
        /** The comment a new comment answers, or null when it starts a thread. */
        val replyTo: Comment? = null,
        val error: String? = null,
    )
}
