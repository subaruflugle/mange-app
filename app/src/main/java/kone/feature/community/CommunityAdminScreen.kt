package kone.feature.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import java.text.DateFormat
import java.util.Date

/** The two halves of the panel: the accounts, and the switch that stops the apps for everyone. */
private enum class AdminSection { Users, Maintenance }

@Composable
fun CommunityAdminScreen() {
    val navigator = LocalNavigator.current
    val viewModel = metroViewModel<CommunityAdminViewModel>()
    val state by viewModel.state.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var section by rememberSaveable { mutableStateOf(AdminSection.Users) }
    var pendingDelete by remember { mutableStateOf<Account?>(null) }

    LaunchedEffect(section, state.app, query) {
        if (section == AdminSection.Users) viewModel.load(query) else viewModel.loadMaintenance()
    }

    pendingDelete?.let { user ->
        DeleteUserDialog(
            user = user,
            onDismiss = { pendingDelete = null },
            onConfirm = {
                viewModel.deleteUser(user.username, query)
                pendingDelete = null
            },
        )
    }

    Scaffold(
        topBar = {
            AppBar(
                title = stringResource(MR.strings.community_admin_panel),
                navigateUp = navigator::pop,
            )
        },
    ) { paddingValues ->
        Column(modifier = Modifier.padding(paddingValues)) {
            TabRow(selectedTabIndex = section.ordinal) {
                AdminSection.entries.forEach { entry ->
                    Tab(
                        selected = section == entry,
                        onClick = { section = entry },
                        text = {
                            Text(
                                text = stringResource(
                                    when (entry) {
                                        AdminSection.Users -> MR.strings.community_admin_tab_users
                                        AdminSection.Maintenance -> MR.strings.community_admin_tab_maintenance
                                    },
                                ),
                            )
                        },
                    )
                }
            }
            state.error?.let {
                Text(
                    text = it.ifEmpty { stringResource(MR.strings.community_error) },
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                )
            }
            when (section) {
                AdminSection.Users -> UsersSection(
                    state = state,
                    query = query,
                    onQueryChange = { query = it },
                    onSelectApp = viewModel::selectApp,
                    onGrant = { user, plan -> viewModel.grant(user.username, plan, query) },
                    onDelete = { pendingDelete = it },
                )

                AdminSection.Maintenance -> MaintenanceSection(
                    maintenance = state.maintenance,
                    isSaving = state.isSavingMaintenance,
                    onSave = viewModel::setMaintenance,
                )
            }
        }
    }
}

@Composable
private fun UsersSection(
    state: CommunityAdminViewModel.State,
    query: String,
    onQueryChange: (String) -> Unit,
    onSelectApp: (AdminApp) -> Unit,
    onGrant: (Account, Plan) -> Unit,
    onDelete: (Account) -> Unit,
) {
    val apps = AdminApp.entries
    TabRow(selectedTabIndex = apps.indexOf(state.app)) {
        apps.forEach { app ->
            Tab(
                selected = state.app == app,
                onClick = { onSelectApp(app) },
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
        onValueChange = onQueryChange,
        label = { Text(text = stringResource(MR.strings.community_admin_search)) },
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .padding(MaterialTheme.padding.medium),
    )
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
            UserCard(user = user, onGrant = { onGrant(user, it) }, onDelete = { onDelete(user) })
        }
    }
}

@Composable
private fun MaintenanceSection(
    maintenance: Maintenance?,
    isSaving: Boolean,
    onSave: (Boolean, String) -> Unit,
) {
    // The switch and the message are the server's until the admin changes them.
    var on by remember(maintenance) { mutableStateOf(maintenance?.maintenance == true) }
    var message by remember(maintenance) { mutableStateOf(maintenance?.message.orEmpty()) }

    Column(
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        modifier = Modifier.padding(MaterialTheme.padding.medium),
    ) {
        Text(
            text = stringResource(
                if (maintenance?.maintenance == true) {
                    MR.strings.community_admin_maintenance_on
                } else {
                    MR.strings.community_admin_maintenance_off
                },
            ),
            style = MaterialTheme.typography.titleMedium,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = on, onCheckedChange = { on = it })
            Text(
                text = stringResource(MR.strings.community_admin_maintenance),
                modifier = Modifier.padding(start = MaterialTheme.padding.small),
            )
        }
        OutlinedTextField(
            value = message,
            onValueChange = { message = it },
            label = { Text(text = stringResource(MR.strings.community_admin_maintenance_message)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = { onSave(on, message) }, enabled = !isSaving) {
            Text(text = stringResource(MR.strings.community_admin_save))
        }
    }
}

@Composable
private fun UserCard(user: Account, onGrant: (Plan) -> Unit, onDelete: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(MaterialTheme.padding.medium)) {
            Text(text = user.username, style = MaterialTheme.typography.titleMedium)
            Text(text = subscriptionText(user), style = MaterialTheme.typography.bodyMedium)
            val until = user.proUntil
            if (until != null && until > 0) {
                Text(
                    text = stringResource(
                        MR.strings.community_plan_until,
                        DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(until)),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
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
                    TextButton(onClick = onDelete) {
                        Text(text = stringResource(MR.strings.community_admin_delete_user))
                    }
                }
            }
        }
    }
}

@Composable
private fun DeleteUserDialog(user: Account, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        title = {
            Text(
                text = stringResource(MR.strings.community_admin_delete_user),
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Text(text = stringResource(MR.strings.community_admin_delete_confirm, user.username))
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(MR.strings.community_admin_delete_user))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        onDismissRequest = onDismiss,
    )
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

    /** Deletes the account and everything it owns; the list is read again so it is gone from the screen too. */
    fun deleteUser(username: String, query: String) {
        viewModelScope.launch {
            try {
                api.deleteAccount(username)
                load(query)
            } catch (e: IOException) {
                state.update { it.copy(error = e.message.orEmpty()) }
            }
        }
    }

    fun loadMaintenance() {
        viewModelScope.launch {
            try {
                val maintenance = api.status()
                state.update { it.copy(maintenance = maintenance) }
            } catch (e: IOException) {
                state.update { it.copy(error = e.message.orEmpty()) }
            }
        }
    }

    fun setMaintenance(on: Boolean, message: String) {
        state.update { it.copy(isSavingMaintenance = true, error = null) }
        viewModelScope.launch {
            try {
                val saved = api.setMaintenance(on, message.trim())
                state.update { it.copy(isSavingMaintenance = false, maintenance = saved) }
            } catch (e: IOException) {
                state.update { it.copy(isSavingMaintenance = false, error = e.message.orEmpty()) }
            }
        }
    }

    data class State(
        val app: AdminApp = AdminApp.Koma,
        val users: List<Account> = emptyList(),
        val isLoading: Boolean = false,
        val error: String? = null,
        val maintenance: Maintenance? = null,
        val isSavingMaintenance: Boolean = false,
    )
}
