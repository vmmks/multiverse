package com.vmmks.multiverse.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vmmks.multiverse.core.Apps
import com.vmmks.multiverse.core.IconFactory
import com.vmmks.multiverse.data.CloneRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Launcher icon of an installed package, loaded off the main thread. */
@Composable
fun AppIcon(pkg: String, size: Dp, version: Any? = null) {
    val ctx = LocalContext.current
    val img by produceState<ImageBitmap?>(null, pkg, version) {
        value = withContext(Dispatchers.IO) {
            Apps.icon(ctx, pkg)?.let { IconFactory.render(it, null, null, null, 0, 144).asImageBitmap() }
        }
    }
    IconBox(img, size)
}

/** Icon of a copy: the installed one when available, otherwise a preview from its settings. */
@Composable
fun CloneIcon(rec: CloneRecord, installed: Boolean, size: Dp, loadCustom: (CloneRecord) -> Bitmap?, dimmed: Boolean = !installed, version: Any? = null) {
    val ctx = LocalContext.current
    val img by produceState<ImageBitmap?>(null, rec, installed, version) {
        value = withContext(Dispatchers.IO) {
            val d = if (installed) Apps.icon(ctx, rec.clonePackage) else null
            if (d != null) {
                IconFactory.render(d, null, null, null, 0, 144).asImageBitmap()
            } else {
                IconFactory.render(Apps.icon(ctx, rec.sourcePackage), loadCustom(rec), rec.color, rec.badge, rec.badgeColor, 144).asImageBitmap()
            }
        }
    }
    IconBox(img, size, dimmed = dimmed)
}

@Composable
private fun IconBox(img: ImageBitmap?, size: Dp, dimmed: Boolean = false) {
    if (img != null) {
        Image(img, null, Modifier.size(size), alpha = if (dimmed) 0.45f else 1f)
    } else {
        Box(Modifier.size(size).clip(RoundedCornerShape(size * 0.22f)).background(MaterialTheme.colorScheme.surfaceVariant))
    }
}

@Composable
fun ColorDot(color: Color, selected: Boolean, onClick: () -> Unit, content: @Composable () -> Unit = {}) {
    Box(
        Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(color)
            .border(if (selected) 3.dp else 0.dp, MaterialTheme.colorScheme.onBackground, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
fun BusyDialog(text: String) {
    Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
        Card {
            Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CircularProgressIndicator(Modifier.size(32.dp))
                Text(text, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** Asks for a password; with [confirm] it asks twice and checks both match. */
@Composable
fun PasswordDialog(title: String, confirm: Boolean, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    val s = LocalStrings.current
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    pw, { pw = it; error = null }, label = { Text(s.password) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (confirm) {
                    OutlinedTextField(
                        pw2, { pw2 = it; error = null }, label = { Text(s.passwordRepeat) }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when {
                    pw.length < 4 -> error = s.passwordShort
                    confirm && pw != pw2 -> error = s.passwordMismatch
                    else -> onOk(pw)
                }
            }) { Text(s.ok) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(s.cancel) } },
    )
}

@Composable
fun SectionTitle(text: String) {
    Spacer(Modifier.height(8.dp))
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}
