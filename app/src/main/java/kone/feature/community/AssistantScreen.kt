package kone.feature.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.input.KeyboardCapitalization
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
import kone.core.navigation.LocalNavigator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import java.io.IOException

/**
 * The assistant: a conversation about manga and manhwa that lives only while the screen is open, the way Koma's
 * does. The answers come from the account's server, which holds the model key; nothing is kept on the device.
 */
@Composable
fun AssistantScreen() {
    val navigator = LocalNavigator.current
    val viewModel = metroViewModel<AssistantViewModel>()
    val state by viewModel.state.collectAsState()
    var input by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty()) listState.animateScrollToItem(state.messages.lastIndex)
    }

    Scaffold(
        topBar = {
            AppBar(
                title = stringResource(MR.strings.community_assistant),
                navigateUp = { navigator.pop() },
            )
        },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .padding(paddingValues)
                .fillMaxSize(),
        ) {
            if (state.isSignedIn) {
                Conversation(
                    state = state,
                    listState = listState,
                    input = input,
                    onInputChange = { input = it },
                    onSend = {
                        viewModel.send(input)
                        input = ""
                    },
                    modifier = Modifier.weight(1f),
                )
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                    modifier = Modifier.padding(MaterialTheme.padding.medium),
                ) {
                    Text(
                        text = stringResource(MR.strings.community_sign_in_required),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    TextButton(onClick = { navigator.push(CommunityAccountRoute) }) {
                        Text(text = stringResource(MR.strings.community_sign_in))
                    }
                }
            }
        }
    }
}

@Composable
private fun Conversation(
    state: AssistantViewModel.State,
    listState: LazyListState,
    input: String,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            contentPadding = PaddingValues(MaterialTheme.padding.medium),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            items(state.messages) { message ->
                Answer(text = message.text, fromUser = message.fromUser)
            }
            if (state.isLoading) {
                item { Answer(text = "…", fromUser = false) }
            }
        }

        state.error?.let {
            Text(
                text = it,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            modifier = Modifier
                .fillMaxWidth()
                .padding(MaterialTheme.padding.medium),
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = onInputChange,
                placeholder = { Text(text = stringResource(MR.strings.community_assistant_hint)) },
                maxLines = 4,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onSend,
                enabled = input.isNotBlank() && !state.isLoading,
            ) {
                Text(text = stringResource(MR.strings.community_assistant_send))
            }
        }
    }
}

@Composable
private fun Answer(text: String, fromUser: Boolean) {
    Surface(
        color = if (fromUser) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        shape = MaterialTheme.shapes.large,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(MaterialTheme.padding.medium),
        )
    }
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class AssistantViewModel(
    private val api: CommunityApi,
) : ViewModel() {

    val state: StateFlow<State>
        field = MutableStateFlow(State(isSignedIn = api.isSignedIn))

    fun send(text: String) {
        val question = text.trim()
        if (question.isEmpty() || state.value.isLoading) return
        val asked = state.value.messages + Message(question, fromUser = true)
        state.update { it.copy(messages = asked, isLoading = true, error = null) }
        viewModelScope.launch {
            try {
                val answer = api.askAssistant(asked.map { it.fromUser to it.text })
                state.update {
                    it.copy(
                        messages = it.messages + Message(answer, fromUser = false),
                        isLoading = false,
                    )
                }
            } catch (e: IOException) {
                state.update { it.copy(isLoading = false, error = e.message.orEmpty()) }
            }
        }
    }

    data class Message(val text: String, val fromUser: Boolean)

    data class State(
        val isSignedIn: Boolean = false,
        val isLoading: Boolean = false,
        val messages: List<Message> = emptyList(),
        val error: String? = null,
    )
}
