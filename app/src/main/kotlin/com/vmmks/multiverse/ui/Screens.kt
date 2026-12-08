@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.vmmks.multiverse.ui

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.vmmks.multiverse.CloneDraft
import com.vmmks.multiverse.MainViewModel
import com.vmmks.multiverse.Screen
import com.vmmks.multiverse.core.Apps
import com.vmmks.multiverse.core.IconFactory
import com.vmmks.multiverse.core.Installer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.vmmks.multiverse.data.CloneRecord

@Composable
fun MultiverseRoot(vm: MainViewModel) {
    MultiverseTheme(vm.dark, vm.lang) {
        val s = LocalStrings.current
        val ctx = LocalContext.current
        val snack = remember { SnackbarHostState() }
        LaunchedEffect(vm.message) {
            val m = vm.message ?: return@LaunchedEffect
            snack.showSnackbar(m)
            if (vm.message == m) vm.message = null
        }
        BackHandler(enabled = vm.screen != Screen.Home) { vm.screen = Screen.Home }

        // Built copies go to the phone's own installer, one at a time.
        val installLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.onInstallerClosed() }
        val confirmLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
        val job = vm.installQueue.firstOrNull()
        LaunchedEffect(job) {
            if (job == null) return@LaunchedEffect
            if (job.files.size == 1) {
                runCatching { installLauncher.launch(Installer.installIntent(ctx, job.files[0])) }
                    .onFailure { vm.onInstallerFailed(it.message) }
            } else {
                val started = withContext(Dispatchers.IO) { Installer.commitSession(ctx, job.files, job.rec.clonePackage) }
                if (!started) vm.onInstallerFailed(null)
            }
        }
        LaunchedEffect(Unit) { Installer.confirmRequests.collect { runCatching { confirmLauncher.launch(it) } } }
        LaunchedEffect(Unit) {
            Installer.sessionDone.collect { pkg ->
                if (vm.installQueue.firstOrNull()?.rec?.clonePackage == pkg) vm.onInstallerClosed()
            }
        }
        when (val sc = vm.screen) {
            Screen.Home -> HomeScreen(vm, snack)
            Screen.Picker -> PickerScreen(vm, snack)
            Screen.Settings -> SettingsScreen(vm, snack)
            is Screen.Editor -> EditorScreen(vm, sc, snack)
        }
        vm.busy?.let { BusyDialog(it) }
        if (vm.needInstallPermission) {
            AlertDialog(
                onDismissRequest = { vm.needInstallPermission = false },
                text = { Text(s.installPermission) },
                confirmButton = {
                    TextButton(onClick = {
                        vm.needInstallPermission = false
                        runCatching { ctx.startActivity(vm.permissionIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }) { Text(s.allow) }
                },
                dismissButton = { TextButton(onClick = { vm.needInstallPermission = false }) { Text(s.cancel) } },
            )
        }
        if (vm.showBackupPrompt) {
            AlertDialog(
                onDismissRequest = { vm.showBackupPrompt = false },
                title = { Text(s.backupPromptTitle) },
                text = { Text(s.backupPromptBody) },
                confirmButton = {
                    TextButton(onClick = { vm.showBackupPrompt = false; vm.screen = Screen.Settings }) { Text(s.keyBackup) }
                },
                dismissButton = { TextButton(onClick = { vm.showBackupPrompt = false }) { Text(s.later) } },
            )
        }
    }
}

@Composable
private fun BackButton(vm: MainViewModel) {
    IconButton(onClick = { vm.screen = Screen.Home }) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, LocalStrings.current.back)
    }
}

@Composable
fun HomeScreen(vm: MainViewModel, snack: SnackbarHostState) {
    val s = LocalStrings.current
    val groups = vm.clones.groupBy { it.sourcePackage }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.title) },
                actions = {
                    IconButton(onClick = { vm.screen = Screen.Settings }) { Icon(Icons.Filled.Settings, s.settings) }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { vm.screen = Screen.Picker; vm.loadApps() },
                icon = { Icon(Icons.Filled.Add, null) },
                text = { Text(s.newCopy) },
            )
        },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        if (groups.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(pad).padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(s.emptyTitle, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                Spacer(Modifier.size(8.dp))
                Text(s.emptyBody, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize().padding(pad),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(groups.keys.toList(), key = { it }) { src -> SourceCard(vm, src, groups.getValue(src)) }
            }
        }
    }
}

@Composable
private fun SourceCard(vm: MainViewModel, src: String, recs: List<CloneRecord>) {
    val s = LocalStrings.current
    val ctx = LocalContext.current
    val label = remember(src, vm.clones) { Apps.label(ctx, src) ?: src }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(src, 40.dp, vm.outdated[src])
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(s.copiesCount(recs.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (src in vm.outdated) {
                    FilledTonalButton(onClick = { vm.updateAll(src) }) {
                        Icon(Icons.Filled.Refresh, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(s.update)
                    }
                }
            }
            Spacer(Modifier.size(12.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                recs.forEach { CloneTile(vm, it) }
                if (recs.size < 10) {
                    Column(Modifier.width(64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            Modifier.size(52.dp)
                                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                                .clickable { vm.openEditor(src) },
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Filled.Add, s.newCopy, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CloneTile(vm: MainViewModel, rec: CloneRecord) {
    val s = LocalStrings.current
    val ctx = LocalContext.current
    val isInstalled = rec.clonePackage in vm.installed
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) vm.export(rec, uri)
    }
    Column(Modifier.width(64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            Box(Modifier.combinedClickable(onClick = { vm.open(rec) }, onLongClick = { menu = true })) {
                CloneIcon(rec, isInstalled, 52.dp, vm::loadCustom)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(if (isInstalled) s.open else s.install) }, onClick = { menu = false; vm.open(rec) })
                DropdownMenuItem(text = { Text(s.edit) }, onClick = { menu = false; vm.openEditor(rec.sourcePackage, rec.id) })
                DropdownMenuItem(text = { Text(s.export) }, onClick = { menu = false; exportLauncher.launch(vm.exportFileName(rec)) })
                DropdownMenuItem(text = { Text(s.delete) }, onClick = { menu = false; confirmDelete = true })
            }
        }
        Text(rec.label, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (!isInstalled) {
            Text(s.notInstalled, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 1)
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            text = { Text(s.deleteConfirm(rec.label)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    vm.delete(rec)?.let { runCatching { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
                }) { Text(s.delete) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(s.cancel) } },
        )
    }
}

@Composable
fun PickerScreen(vm: MainViewModel, snack: SnackbarHostState) {
    val s = LocalStrings.current
    var query by rememberSaveable { mutableStateOf("") }
    Scaffold(
        topBar = { TopAppBar(title = { Text(s.pickApp) }, navigationIcon = { BackButton(vm) }) },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            OutlinedTextField(
                query, { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text(s.search) },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                singleLine = true,
            )
            val list = vm.apps
            if (list == null) {
                LaunchedEffect(Unit) { vm.loadApps() }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                val q = query.trim().lowercase()
                val shown = if (q.isEmpty()) list else list.filter { it.label.lowercase().contains(q) || it.pkg.contains(q) }
                LazyColumn(Modifier.fillMaxSize()) {
                    items(shown, key = { it.pkg }) { a ->
                        ListItem(
                            headlineContent = { Text(a.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = { Text(a.pkg, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingContent = { AppIcon(a.pkg, 40.dp) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable { vm.openEditor(a.pkg) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun EditorScreen(vm: MainViewModel, sc: Screen.Editor, snack: SnackbarHostState) {
    val s = LocalStrings.current
    val ctx = LocalContext.current
    val existing = remember(sc) { vm.clones.firstOrNull { it.id == sc.editId } }
    val sourceLabel = remember(sc.source) { Apps.label(ctx, sc.source) ?: sc.source }
    val sourceIcon = remember(sc.source) { Apps.icon(ctx, sc.source) }
    val index = remember(sc) {
        existing?.let { vm.copiesOf(sc.source).indexOf(it) + 1 } ?: (vm.nextIndex(sc.source) ?: 1)
    }
    var label by rememberSaveable(sc) { mutableStateOf(existing?.label ?: "$sourceLabel $index") }
    var pkg by rememberSaveable(sc) { mutableStateOf(existing?.clonePackage ?: vm.defaultPackage(sc.source)) }
    var color by remember(sc) { mutableStateOf(if (existing != null) existing.color else IconFactory.palette[(index - 1) % IconFactory.palette.size]) }
    var picked by remember(sc) { mutableStateOf<Bitmap?>(null) }
    var keepCustom by remember(sc) { mutableStateOf(existing?.customIcon == true) }
    val existingCustom = remember(sc) { vm.loadCustom(existing) }
    var badgeOn by remember(sc) { mutableStateOf(existing == null || existing.badge != null) }
    var badgeText by remember(sc) { mutableStateOf((existing?.badge ?: index).toString()) }
    var badgeColor by remember(sc) { mutableStateOf(existing?.badgeColor ?: IconFactory.badgeColors[0]) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val bmp = uri?.let { vm.decodePicked(it) }
        if (bmp != null) { picked = bmp; keepCustom = false }
    }
    val shownCustom = picked ?: if (keepCustom) existingCustom else null
    val badgeNumber = if (badgeOn) badgeText.toIntOrNull() else null
    val preview = remember(shownCustom, color, badgeNumber, badgeColor) {
        IconFactory.render(sourceIcon, shownCustom, if (shownCustom != null) null else color, badgeNumber, badgeColor).asImageBitmap()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (existing == null) s.newCopyOf(sourceLabel) else s.editCopy, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { BackButton(vm) },
            )
        },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Image(preview, null, Modifier.size(96.dp))
                Text(s.livePreview, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedTextField(label, { label = it }, label = { Text(s.appName) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                pkg, { pkg = it.trim() },
                label = { Text(s.packageName) },
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(s.icon, style = MaterialTheme.typography.titleSmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                ColorDot(MaterialTheme.colorScheme.surfaceVariant, shownCustom == null && color == null, onClick = {
                    color = null; picked = null; keepCustom = false
                }) { AppIcon(sc.source, 26.dp) }
                IconFactory.palette.forEach { c ->
                    ColorDot(Color(c), shownCustom == null && color == c, onClick = { color = c; picked = null; keepCustom = false })
                }
                OutlinedButton(onClick = { gallery.launch("image/*") }) { Text(s.iconGallery) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.badge, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Switch(badgeOn, { badgeOn = it })
            }
            if (badgeOn) {
                OutlinedTextField(
                    badgeText, { v -> badgeText = v.filter { it.isDigit() }.take(2) },
                    label = { Text(s.badgeNumber) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(s.badgeColor, style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    IconFactory.badgeColors.forEach { c -> ColorDot(Color(c), badgeColor == c, onClick = { badgeColor = c }) }
                }
            }
            Button(
                onClick = {
                    vm.submit(
                        sc.source, sc.editId,
                        CloneDraft(
                            label = label, pkg = pkg, color = color, custom = picked, keepCustom = keepCustom,
                            badge = if (badgeOn) badgeText.toIntOrNull() ?: -1 else null, badgeColor = badgeColor,
                        ),
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (existing == null) s.buildInstall else s.rebuildInstall) }
        }
    }
}

@Composable
fun SettingsScreen(vm: MainViewModel, snack: SnackbarHostState) {
    val s = LocalStrings.current
    var askBackupPassword by remember { mutableStateOf(false) }
    var backupPassword by remember { mutableStateOf<String?>(null) }
    var restoreUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val backupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val pw = backupPassword
        backupPassword = null
        if (uri != null && pw != null) vm.backupKey(uri, pw)
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> restoreUri = uri }

    Scaffold(
        topBar = { TopAppBar(title = { Text(s.settings) }, navigationIcon = { BackButton(vm) }) },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionTitle(s.language)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = vm.lang == "fa", onClick = { vm.setLanguage("fa") }, label = { Text("فارسی") })
                FilterChip(selected = vm.lang == "en", onClick = { vm.setLanguage("en") }, label = { Text("English") })
            }
            SectionTitle(s.theme)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = vm.dark, onClick = { vm.setDarkTheme(true) }, label = { Text(s.themeDark) })
                FilterChip(selected = !vm.dark, onClick = { vm.setDarkTheme(false) }, label = { Text(s.themeLight) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.showSystem, Modifier.weight(1f))
                Switch(vm.showSystem, { vm.setShowSystemApps(it) })
            }
            SectionTitle(s.keySection)
            Text(s.keyInfo, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { askBackupPassword = true }) { Text(s.keyBackup) }
                OutlinedButton(onClick = { restoreLauncher.launch(arrayOf("*/*")) }) { Text(s.keyRestore) }
            }
            SectionTitle(s.help)
            Text(s.helpText, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.size(8.dp))
            Text("${s.version} ${vm.versionName()}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (askBackupPassword) {
        PasswordDialog(s.keyBackup, confirm = true, onDismiss = { askBackupPassword = false }) { pw ->
            askBackupPassword = false
            backupPassword = pw
            backupLauncher.launch("multiverse-key.mvk")
        }
    }
    restoreUri?.let { uri ->
        PasswordDialog(s.keyRestore, confirm = false, onDismiss = { restoreUri = null }) { pw ->
            restoreUri = null
            vm.restoreKey(uri, pw)
        }
    }
}
