package com.hippo.ehviewer.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.gallery.ArchivePasswordResult
import com.hippo.ehviewer.gallery.PasswdInvalidator
import com.hippo.ehviewer.ui.tools.DialogState
import com.hippo.ehviewer.ui.tools.dialog
import com.hippo.ehviewer.util.ArchivePasswordStore
import kotlin.coroutines.resume
import kotlinx.coroutines.launch

context(_: DialogState)
suspend fun awaitArchivePassword(
    onUserDismiss: (() -> Unit)? = null,
    invalidator: PasswdInvalidator,
): ArchivePasswordResult = dialog { cont ->
    val scope = rememberCoroutineScope()
    var password by remember(cont) { mutableStateOf("") }
    var passwordVisible by remember(cont) { mutableStateOf(false) }
    var error by remember(cont) { mutableStateOf<String?>(null) }
    var verifying by remember(cont) { mutableStateOf(false) }

    var rememberPassword by remember(cont) { mutableStateOf(Settings.archiveRememberPassword.value) }
    var usePasswordBook by remember(cont) { mutableStateOf(Settings.archiveUsePasswordBook.value) }
    var addToPasswordBook by remember(cont) { mutableStateOf(Settings.archiveAddToPasswordBook.value) }
    var bookCount by remember(cont) { mutableIntStateOf(0) }
    var clearedNotice by remember(cont) { mutableStateOf(false) }

    val emptyErrorText = stringResource(R.string.passwd_cannot_be_empty)
    val wrongErrorText = stringResource(R.string.passwd_wrong)

    LaunchedEffect(cont) {
        bookCount = withIOContext { ArchivePasswordStore.getPasswordBook().size }
    }

    fun submit() {
        if (verifying) return
        if (password.isBlank()) {
            error = emptyErrorText
            return
        }
        verifying = true
        error = null
        scope.launch {
            val ok = withIOContext { invalidator(password) }
            verifying = false
            if (ok) {
                if (cont.isActive) {
                    cont.resume(
                        ArchivePasswordResult(
                            password = password,
                            rememberPassword = rememberPassword,
                            addToPasswordBook = addToPasswordBook,
                        ),
                    )
                }
            } else {
                error = wrongErrorText
            }
        }
    }

    AlertDialog(
        onDismissRequest = {
            if (!verifying) {
                cont.cancel()
                onUserDismiss?.invoke()
            }
        },
        title = { Text(text = stringResource(R.string.archive_need_passwd)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = !verifying,
                    label = { Text(text = stringResource(R.string.archive_passwd)) },
                    visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                imageVector = if (passwordVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = null,
                            )
                        }
                    },
                    supportingText = error?.let { msg -> { Text(text = msg) } },
                    isError = error != null,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
                ArchivePasswordToggleRow(
                    label = stringResource(R.string.archive_remember_password),
                    checked = rememberPassword,
                    enabled = !verifying,
                    onCheckedChange = {
                        rememberPassword = it
                        Settings.archiveRememberPassword.value = it
                    },
                )
                ArchivePasswordToggleRow(
                    label = stringResource(R.string.archive_use_password_book),
                    checked = usePasswordBook,
                    enabled = !verifying,
                    onCheckedChange = {
                        usePasswordBook = it
                        Settings.archiveUsePasswordBook.value = it
                    },
                )
                ArchivePasswordToggleRow(
                    label = stringResource(R.string.archive_add_to_password_book),
                    checked = addToPasswordBook,
                    enabled = !verifying,
                    onCheckedChange = {
                        addToPasswordBook = it
                        Settings.archiveAddToPasswordBook.value = it
                    },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(
                        onClick = {
                            scope.launch {
                                withIOContext { ArchivePasswordStore.clearPasswordBook() }
                                bookCount = 0
                                clearedNotice = true
                            }
                        },
                        enabled = !verifying && bookCount > 0,
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        val label = stringResource(R.string.archive_clear_password_book)
                        Text(text = if (bookCount > 0) "$label ($bookCount)" else label)
                    }
                    if (clearedNotice) {
                        Text(
                            text = stringResource(R.string.archive_password_book_cleared),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    cont.cancel()
                    onUserDismiss?.invoke()
                },
                enabled = !verifying,
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(text = stringResource(android.R.string.cancel))
            }
        },
        confirmButton = {
            TextButton(
                onClick = ::submit,
                enabled = !verifying,
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(text = stringResource(android.R.string.ok))
            }
        },
    )
}

@Composable
private fun ArchivePasswordToggleRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f).padding(end = 12.dp),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}
