package kone.feature.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.R
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Signing in and creating an account on one form, laid out the way Koma's sign-in is: the app's icon, a title and
 * a line about what the account keeps, the two fields, one button for the mode the form is in, and a text button
 * that switches between signing in and creating an account.
 */
@Composable
internal fun SignInForm(
    error: String?,
    isLoading: Boolean,
    onSignIn: (username: String, password: String) -> Unit,
    onRegister: (username: String, password: String) -> Unit,
) {
    var username by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var isRegister by rememberSaveable { mutableStateOf(false) }
    var showPassword by rememberSaveable { mutableStateOf(false) }
    var checked by rememberSaveable { mutableStateOf(false) }

    val name = username.trim()
    val usernameInvalid = checked && name.length < USERNAME_MIN
    val passwordInvalid = checked && password.length < PASSWORD_MIN

    fun submit() {
        checked = true
        if (name.length < USERNAME_MIN || password.length < PASSWORD_MIN) return
        if (isRegister) onRegister(name, password) else onSignIn(name, password)
    }

    val title = stringResource(if (isRegister) MR.strings.community_register else MR.strings.community_sign_in)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_kone),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(96.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = stringResource(MR.strings.community_sign_in_summary),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = username,
            onValueChange = { username = it.take(USERNAME_MAX) },
            label = { Text(text = stringResource(MR.strings.community_username)) },
            isError = usernameInvalid,
            supportingText = if (usernameInvalid) {
                { Text(text = stringResource(MR.strings.community_username_invalid)) }
            } else {
                null
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it.take(PASSWORD_MAX) },
            label = { Text(text = stringResource(MR.strings.community_password)) },
            isError = passwordInvalid,
            supportingText = if (passwordInvalid) {
                { Text(text = stringResource(MR.strings.community_password_invalid)) }
            } else {
                null
            },
            trailingIcon = {
                TextButton(onClick = { showPassword = !showPassword }) {
                    Text(
                        text = stringResource(
                            if (showPassword) {
                                MR.strings.community_hide_password
                            } else {
                                MR.strings.community_show_password
                            },
                        ),
                    )
                }
            },
            singleLine = true,
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.fillMaxWidth(),
        )

        error?.let {
            Text(
                text = it.ifEmpty { stringResource(MR.strings.community_error) },
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (isLoading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Button(
            onClick = ::submit,
            enabled = !isLoading,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(text = title)
        }
        TextButton(
            onClick = { isRegister = !isRegister },
            enabled = !isLoading,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = stringResource(
                    if (isRegister) MR.strings.community_have_account else MR.strings.community_no_account,
                ),
            )
        }
    }
}

private const val USERNAME_MIN = 3
private const val USERNAME_MAX = 32
private const val PASSWORD_MIN = 6
private const val PASSWORD_MAX = 128
