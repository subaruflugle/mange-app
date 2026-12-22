package kone.feature.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import kone.core.navigation.LocalNavigator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import java.io.IOException

@Composable
fun CommunityAdminScreen() {
    val navigator = LocalNavigator.current
    val viewModel = metroViewModel<CommunityAdminViewModel>()
    val state by viewModel.state.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    val apps = AdminApp.entries

    LaunchedEffect(state.app, query) { viewModel.load(query) }

    Scaffold(
        topBar = {
            AppBar(
                title = stringResource(MR.strings.community_admin_panel),
                navigateUp = navigator::pop,
            )
        },
    ) { paddingValues ->
        Column(modifier = Modifier.padding(paddingValues)) {
            TabRow(selectedTabIndex = apps.indexOf(state.app)) {
                apps.forEach { app ->
                    Tab(
                        selected = state.app == app,
                        onClick = { viewModel.selectApp(app) },
                        text = {
                            Text(
                                text = stringResource(
                                    when (app) {
                                        AdminApp.Koma -> MR.strings.community_admin_koma_users
                                        AdminApp.Kone -> MR.strings.community_admin_kone_users
                                    },
                                ),
                            )
                        },
                    )
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(text = stringResource(MR.strings.community_admin_search)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(MaterialTheme.padding.medium),
            )
            state.error?.let {
                Text(
                    text = it.ifEmpty { stringResource(MR.strings.community_error) },
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                )
            }
            if (state.users.isEmpty() && !state.isLoading) {
                Text(
                    text = stringResource(MR.strings.community_admin_no_users),
                    modifier = Modifier.padding(MaterialTheme.padding.medium),
                )
            }
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
            ) {
                items(state.users, key = { it.username }) { user ->
                    UserCard(user = user, onGrant = { plan -> viewModel.grant(user.username, plan, query) })
                }
            }
        }
    }
}

@Composable
private fun UserCard(user: Account, onGrant: (Plan) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(MaterialTheme.padding.medium)) {
            Text(text = user.username, style = MaterialTheme.typography.titleMedium)
            Text(text = subscriptionText(user), style = MaterialTheme.typography.bodyMedium)
            if (!user.isAdmin) {
                Row(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                    TextButton(onClick = { onGrant(Plan.Monthly) }) {
                        Text(text = stringResource(MR.strings.community_plan_monthly))
                    }
                    TextButton(onClick = { onGrant(Plan.Yearly) }) {
                        Text(text = stringResource(MR.strings.community_plan_yearly))
                    }
                    TextButton(onClick = { onGrant(Plan.None) }) {
                        Text(text = stringResource(MR.strings.community_admin_remove))
                    }
                }
            }
        }
    }
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class CommunityAdminViewModel(
    private val api: CommunityApi,
) : ViewModel() {

    val state: StateFlow<State>
        field = MutableStateFlow(State())

    fun selectApp(app: AdminApp) = state.update { it.copy(app = app, users = emptyList()) }

    fun load(query: String) {
        viewModelScope.launch {
            state.update { it.copy(isLoading = true, error = null) }
            try {
                val users = api.adminUsers(query.trim(), state.value.app)
                state.update { it.copy(isLoading = false, users = users) }
            } catch (e: IOException) {
                state.update { it.copy(isLoading = false, error = e.message.orEmpty()) }
            }
        }
    }

    fun grant(username: String, plan: Plan, query: String) {
        viewModelScope.launch {
            try {
                api.grant(username, plan, state.value.app)
                load(query)
            } catch (e: IOException) {
                state.update { it.copy(error = e.message.orEmpty()) }
            }
        }
    }

    data class State(
        val app: AdminApp = AdminApp.Koma,
        val users: List<Account> = emptyList(),
        val isLoading: Boolean = false,
        val error: String? = null,
    )
}
