package kone.feature.community

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.AppBar
import kone.core.navigation.CommunityAdminRoute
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

/**
 * The account screen: signing in, creating an account, and the subscription state of the one signed in.
 *
 * @param isGate true when this screen is the whole app for now, as on a fresh install: there is nothing behind
 * it to go back to, and it closes itself once an account is in.
 */
@Composable
fun CommunityAccountScreen(isGate: Boolean = false) {
    val navigator = LocalNavigator.current
    val viewModel = metroViewModel<CommunityAccountViewModel>()
    val username by viewModel.username.collectAsState(initial = "")
    val state by viewModel.state.collectAsState()
    var name by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }

    if (isGate) {
        // The app needs an account, so the gate is not a screen that can be dismissed.
        BackHandler(enabled = true) {}
        LaunchedEffect(username) {
            if (username.isNotEmpty()) navigator.pop()
        }
    }

    Scaffold(
        topBar = {
            AppBar(
                title = stringResource(MR.strings.community_account),
                navigateUp = if (isGate) null else ({ navigator.pop() }),
            )
        },
    ) { paddingValues ->
        Column(
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            modifier = Modifier
                .padding(paddingValues)
                .padding(MaterialTheme.padding.medium),
        ) {
            if (isGate && username.isEmpty()) {
                Text(
                    text = stringResource(MR.strings.community_gate_body),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (username.isNotEmpty()) {
                Text(text = stringResource(MR.strings.community_signed_in_as, username))
                val account = state.account
                if (account != null) {
                    Text(text = subscriptionText(account))
                }
                state.message?.let { Text(text = it.ifEmpty { stringResource(MR.strings.community_error) }) }
                Button(onClick = viewModel::sync, enabled = !state.isLoading) {
                    Text(text = stringResource(MR.strings.community_sync))
                }
                if (account?.isAdmin == true) {
                    OutlinedButton(onClick = { navigator.push(CommunityAdminRoute) }) {
                        Text(text = stringResource(MR.strings.community_admin_panel))
                    }
                }
                OutlinedButton(onClick = viewModel::signOut) {
                    Text(text = stringResource(MR.strings.community_sign_out))
                }
            } else {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(text = stringResource(MR.strings.community_username)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(text = stringResource(MR.strings.community_password)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                state.error?.let {
                    Text(
                        text = it.ifEmpty { stringResource(MR.strings.community_error) },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                    Button(
                        onClick = { viewModel.signIn(name, password) },
                        enabled = !state.isLoading,
                    ) {
                        Text(text = stringResource(MR.strings.community_sign_in))
                    }
                    OutlinedButton(
                        onClick = { viewModel.register(name, password) },
                        enabled = !state.isLoading,
                    ) {
                        Text(text = stringResource(MR.strings.community_register))
                    }
                }
            }
        }
    }
}

@Composable
internal fun subscriptionText(account: Account): String {
    val plan = when {
        account.isAdmin -> stringResource(MR.strings.community_plan_admin)
        account.pro && account.proPlan == Plan.Yearly.id -> stringResource(MR.strings.community_plan_yearly)
        account.pro -> stringResource(MR.strings.community_plan_monthly)
        else -> stringResource(MR.strings.community_plan_none)
    }
    return stringResource(MR.strings.community_subscription, plan)
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class CommunityAccountViewModel(
    private val api: CommunityApi,
    private val sync: CommunitySync,
) : ViewModel() {

    val username = api.username

    init {
        if (api.isSignedIn) refreshAccount()
    }

    val state: StateFlow<State>
        field = MutableStateFlow(State())

    fun signIn(username: String, password: String) = authenticate { api.signIn(username, password) }

    fun register(username: String, password: String) = authenticate { api.register(username, password) }

    fun signOut() {
        api.signOut()
        state.update { State() }
    }

    fun sync() {
        state.update { it.copy(isLoading = true, message = null) }
        viewModelScope.launch {
            val message = try {
                sync.sync()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The sync path can fail outside its network calls too; the screen says so instead of crashing
                logcat(LogPriority.ERROR, e)
                e.message.orEmpty()
            }
            state.update { it.copy(isLoading = false, message = message) }
        }
    }

    private fun refreshAccount() {
        viewModelScope.launch {
            try {
                val account = api.account()
                state.update { it.copy(account = account) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The status is only shown, so it stays hidden until the next visit
            }
        }
    }

    private fun authenticate(request: suspend () -> Unit) {
        state.update { State(isLoading = true) }
        viewModelScope.launch {
            val error = try {
                request()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
                e.message.orEmpty()
            }
            state.update { State(error = error) }
            if (error == null) {
                refreshAccount()
                sync()
            }
        }
    }

    data class State(
        val isLoading: Boolean = false,
        val error: String? = null,
        val message: String? = null,
        val account: Account? = null,
    )
}
