package kone.feature.community

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import java.io.ByteArrayOutputStream

/**
 * Editing the account: the display name, the bio, and the two pictures. The server takes JPEGs only, and only
 * for a paid plan, so the picture is shrunk here before it is sent and a refusal is shown as it comes back.
 */
@Composable
fun AccountEditDialog(
    display: String?,
    bio: String?,
    onSave: (String?, String?) -> Unit,
    onUpload: (String, ByteArray) -> Unit,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf(display.orEmpty()) }
    var about by rememberSaveable { mutableStateOf(bio.orEmpty()) }
    var picking by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val kind = picking ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val jpeg = readJpeg(context, uri)
            if (jpeg != null) onUpload(kind, jpeg)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(MR.strings.community_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(text = stringResource(MR.strings.community_display_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = about,
                    onValueChange = { about = it },
                    label = { Text(text = stringResource(MR.strings.community_bio)) },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                PictureRow(
                    label = stringResource(MR.strings.community_avatar),
                    onChange = {
                        picking = "avatar"
                        picker.launch("image/*")
                    },
                    onRemove = { onRemove("avatar") },
                )
                PictureRow(
                    label = stringResource(MR.strings.community_banner),
                    onChange = {
                        picking = "cover"
                        picker.launch("image/*")
                    },
                    onRemove = { onRemove("cover") },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name.trim(), about.trim()) }) {
                Text(text = stringResource(MR.strings.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
}

@Composable
private fun PictureRow(label: String, onChange: () -> Unit, onRemove: () -> Unit) {
    Row(
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        TextButton(onClick = onChange) { Text(text = stringResource(MR.strings.community_change)) }
        TextButton(onClick = onRemove) { Text(text = stringResource(MR.strings.action_remove)) }
    }
}

/** The picked picture as a JPEG the server will take: no more than 100 KB, no wider than 600 px. */
private suspend fun readJpeg(context: Context, uri: Uri): ByteArray? = withContext(Dispatchers.IO) {
    val original = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        ?: return@withContext null
    val longest = maxOf(original.width, original.height)
    val scaled = if (longest > 600) {
        val ratio = 600f / longest
        Bitmap.createScaledBitmap(
            original,
            (original.width * ratio).toInt().coerceAtLeast(1),
            (original.height * ratio).toInt().coerceAtLeast(1),
            true,
        )
    } else {
        original
    }
    var quality = 85
    var bytes = compress(scaled, quality)
    while (bytes.size > MAX_IMAGE_BYTES && quality > 40) {
        quality -= 10
        bytes = compress(scaled, quality)
    }
    bytes
}

private fun compress(bitmap: Bitmap, quality: Int): ByteArray {
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
    return out.toByteArray()
}

private const val MAX_IMAGE_BYTES = 100_000
