package kone.feature.community

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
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
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * The account screen: signing in, creating an account, and the account itself once signed in - its picture, its
 * plan, how many accounts it follows, the way to subscribe, and signing out.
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
    var showEdit by rememberSaveable { mutableStateOf(false) }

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
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            modifier = Modifier
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(MaterialTheme.padding.medium),
        ) {
            if (isGate && username.isEmpty()) {
                Text(
                    text = stringResource(MR.strings.community_gate_body),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (username.isNotEmpty()) {
                AccountHeader(
                    username = username,
                    account = state.account,
                    profile = state.profile,
                    avatarUrl = state.avatarUrl,
                    coverUrl = state.coverUrl,
                )
                if (state.profile != null) {
                    OutlinedButton(onClick = { showEdit = true }) {
                        Text(text = stringResource(MR.strings.community_edit))
                    }
                }
                state.message?.let { Text(text = it.ifEmpty { stringResource(MR.strings.community_error) }) }
                SubscriptionPlans()
                Button(onClick = viewModel::sync, enabled = !state.isLoading) {
                    Text(text = stringResource(MR.strings.community_sync))
                }
                // What the account actually answered: a sync that saved nothing must not look like one that did
                state.backup?.let { Text(text = backupText(it), style = MaterialTheme.typography.bodySmall) }
                if (state.account?.isAdmin == true) {
                    OutlinedButton(onClick = { navigator.push(CommunityAdminRoute) }) {
                        Text(text = stringResource(MR.strings.community_admin_panel))
                    }
                }
                OutlinedButton(onClick = viewModel::signOut) {
                    Text(text = stringResource(MR.strings.community_sign_out))
                }
                val profile = state.profile
                if (showEdit && profile != null) {
                    AccountEditDialog(
                        display = profile.display,
                        bio = profile.bio,
                        onSave = { display, bio ->
                            viewModel.saveProfile(display, bio)
                            showEdit = false
                        },
                        onUpload = viewModel::uploadImage,
                        onRemove = viewModel::removeImage,
                        onDismiss = { showEdit = false },
                    )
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

/** The signed-in account at the top of the screen: its banner, its picture, its name, its plan and its counts. */
@Composable
private fun AccountHeader(
    username: String,
    account: Account?,
    profile: Profile?,
    avatarUrl: String?,
    coverUrl: String?,
) {
    if (coverUrl != null) {
        AsyncImage(
            model = coverUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp)
                .clip(MaterialTheme.shapes.large),
        )
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .padding(top = MaterialTheme.padding.medium)
            .size(96.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer),
    ) {
        if (avatarUrl != null) {
            AsyncImage(
                model = avatarUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = username.take(1).uppercase(),
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
    Text(text = profile?.display ?: username, style = MaterialTheme.typography.headlineSmall)
    if (!profile?.display.isNullOrBlank()) {
        Text(
            text = "@$username",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    val about = profile?.bio
    if (!about.isNullOrBlank()) {
        Text(
            text = about,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
        )
    }
    if (account != null) {
        Text(text = subscriptionText(account), style = MaterialTheme.typography.bodyLarge)
    }
    if (profile != null) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.large),
            modifier = Modifier.padding(vertical = MaterialTheme.padding.small),
        ) {
            FollowCount(
                count = profile.following,
                label = stringResource(MR.strings.community_following),
            )
            FollowCount(
                count = profile.followers,
                label = stringResource(MR.strings.community_followers),
            )
        }
    }
}

@Composable
private fun FollowCount(count: Int, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = count.toString(), style = MaterialTheme.typography.titleLarge)
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** What Pro gives and the two plans; either card opens the admin on Telegram, who turns the plan on. */
@Composable
private fun SubscriptionPlans() {
    val uriHandler = LocalUriHandler.current
    Text(
        text = stringResource(MR.strings.community_pro_title),
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Start,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = MaterialTheme.padding.medium),
    )
    Text(
        text = stringResource(MR.strings.community_pro_summary),
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Start,
        modifier = Modifier.fillMaxWidth(),
    )
    PlanCard(
        title = stringResource(MR.strings.community_plan_monthly),
        onClick = { uriHandler.openUri(TELEGRAM_URL) },
    )
    PlanCard(
        title = stringResource(MR.strings.community_plan_yearly),
        onClick = { uriHandler.openUri(TELEGRAM_URL) },
    )
}

@Composable
private fun PlanCard(title: String, onClick: () -> Unit) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .clickable(onClick = onClick)
                .padding(MaterialTheme.padding.medium),
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = stringResource(MR.strings.community_pro_contact),
                style = MaterialTheme.typography.bodySmall,
            )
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

private const val TELEGRAM_URL = "https://t.me/MotgerNot"

/** The last copy the account took, or the reason the last attempt did not take one. */
@Composable
private fun backupText(last: AccountBackupState.Last): String {
    if (!last.hasSaved) return stringResource(MR.strings.community_sync_never)
    val savedAt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(last.savedAt))
    val saved = stringResource(MR.strings.community_sync_last, savedAt, megabytes(last.bytes))
    if (last.lastSucceeded) return saved
    val failure = last.result.ifBlank { stringResource(MR.strings.community_error) }
    return saved + " · " + stringResource(MR.strings.community_sync_failed, failure)
}

/** A backup's size as a person reads it, in megabytes to one decimal. */
internal fun megabytes(bytes: Long): String = String.format(Locale.ROOT, "%.1f MB", bytes / 1_000_000.0)

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class CommunityAccountViewModel(
    private val api: CommunityApi,
    private val sync: CommunitySync,
    private val backupState: AccountBackupState,
) : ViewModel() {

    val username = api.username

    init {
        if (api.isSignedIn) refreshAccount()
        state.update { it.copy(backup = backupState.last) }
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
            state.update { it.copy(isLoading = false, message = message, backup = backupState.last) }
        }
    }

    fun saveProfile(display: String?, bio: String?) = applyProfile { api.editProfile(display, bio) }

    fun uploadImage(kind: String, jpeg: ByteArray) = applyProfile { api.uploadImage(kind, jpeg) }

    fun removeImage(kind: String) = applyProfile { api.deleteImage(kind) }

    /** Runs a change to the account and shows the profile the server answers with, pictures included. */
    private fun applyProfile(request: suspend () -> Profile) {
        state.update { it.copy(isLoading = true) }
        viewModelScope.launch {
            try {
                val profile = request()
                state.update {
                    it.copy(
                        profile = profile,
                        avatarUrl = api.avatarUrl(profile.username, profile.avatarVersion),
                        coverUrl = api.coverUrl(profile.username, profile.coverVersion),
                        isLoading = false,
                        message = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.update { it.copy(isLoading = false, message = e.message.orEmpty()) }
            }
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
            try {
                val profile = api.myProfile()
                state.update {
                    it.copy(
                        profile = profile,
                        avatarUrl = api.avatarUrl(profile.username, profile.avatarVersion),
                        coverUrl = api.coverUrl(profile.username, profile.coverVersion),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The counts are only shown, so they stay hidden until the next visit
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
        val backup: AccountBackupState.Last? = null,
        val account: Account? = null,
        val profile: Profile? = null,
        val avatarUrl: String? = null,
        val coverUrl: String? = null,
    )
}
