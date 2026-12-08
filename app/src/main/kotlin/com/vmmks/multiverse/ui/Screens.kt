@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalTextApi::class)

package com.vmmks.multiverse.ui

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vmmks.multiverse.CloneDraft
import com.vmmks.multiverse.MainViewModel
import com.vmmks.multiverse.R
import com.vmmks.multiverse.Screen
import com.vmmks.multiverse.core.Apps
import com.vmmks.multiverse.core.CloneRunner
import com.vmmks.multiverse.core.IconFactory
import com.vmmks.multiverse.core.Installer
import com.vmmks.multiverse.data.CloneRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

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
        BackHandler(enabled = vm.screen != Screen.Home) {
            if (vm.screen == Screen.Build) vm.closeBuild() else vm.screen = Screen.Home
        }

        // Install: hand the files to the phone's own installer; it can be asked again any time.
        var installingPkg by remember { mutableStateOf<String?>(null) }
        val installLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            installingPkg?.let { vm.onInstallerClosed(it) }
        }
        val confirmLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
        val request = vm.installRequest
        LaunchedEffect(request) {
            val r = request ?: return@LaunchedEffect
            vm.consumeInstallRequest()
            installingPkg = r.rec.clonePackage
            if (r.files.size == 1) {
                runCatching { installLauncher.launch(Installer.installIntent(ctx, r.files[0])) }
                    .onFailure { vm.onInstallFailed(it.message) }
            } else {
                val started = withContext(Dispatchers.IO) { Installer.commitSession(ctx, r.files, r.rec.clonePackage) }
                if (!started) vm.onInstallFailed(null)
            }
        }
        LaunchedEffect(Unit) { Installer.confirmRequests.collect { runCatching { confirmLauncher.launch(it) } } }
        LaunchedEffect(Unit) { Installer.sessionDone.collect { vm.onInstallerClosed(it) } }

        CosmicBackground(vm.dark) {
            AnimatedContent(
                targetState = vm.screen,
                transitionSpec = { (fadeIn(tween(280)) + scaleIn(tween(280), initialScale = 0.96f)) togetherWith fadeOut(tween(180)) },
                label = "screens",
            ) { sc ->
                when (sc) {
                    Screen.Home -> HomeScreen(vm, snack)
                    Screen.Picker -> PickerScreen(vm, snack)
                    Screen.Settings -> SettingsScreen(vm, snack)
                    Screen.Build -> BuildScreen(vm)
                    is Screen.Editor -> EditorScreen(vm, sc, snack)
                }
            }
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

/** Fades and slides content in, a little later for each [index]. */
@Composable
private fun Appear(index: Int, content: @Composable () -> Unit) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(60L * index.coerceAtMost(10)); shown = true }
    AnimatedVisibility(
        shown,
        enter = fadeIn(tween(420)) + slideInVertically(tween(480)) { it / 3 } + scaleIn(tween(480), initialScale = 0.94f),
    ) { content() }
}

@Composable
private fun clearBars() = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent)

@Composable
private fun BackButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(Icons.AutoMirrored.Filled.ArrowBack, LocalStrings.current.back) }
}

@Composable
fun HomeScreen(vm: MainViewModel, snack: SnackbarHostState) {
    val s = LocalStrings.current
    val groups = vm.clones.groupBy { it.sourcePackage }
    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { GradientTitle(s.title) },
                actions = { IconButton(onClick = { vm.screen = Screen.Settings }) { Icon(Icons.Filled.Settings, s.settings) } },
                colors = clearBars(),
            )
        },
        floatingActionButton = { FabGlow(s.newCopy) { vm.screen = Screen.Picker; vm.loadApps() } },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            val ses = vm.session
            if (ses != null) {
                BuildBanner(ses.finished, ses.error != null, ses.progress) { vm.screen = Screen.Build }
            }
            if (groups.isEmpty()) {
                Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Orbits(260.dp, null)
                        Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(170.dp))
                    }
                    Text(s.emptyTitle, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Text(s.emptyBody, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 110.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    itemsIndexed(groups.keys.toList(), key = { _, k -> k }) { i, src ->
                        Appear(i) { SourceCard(vm, src, groups.getValue(src)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun FabGlow(text: String, onClick: () -> Unit) {
    val t = rememberInfiniteTransition(label = "fab")
    val halo by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1800), RepeatMode.Restart), label = "halo")
    Box(contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .graphicsLayer { scaleX = 1f + 0.18f * halo; scaleY = 1f + 0.4f * halo; alpha = 0.7f * (1f - halo) }
                .size(width = 176.dp, height = 58.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Brush.horizontalGradient(Cosmos.gradient)),
        )
        GlowButton(text, Modifier.width(176.dp), leading = { Icon(Icons.Filled.Add, null, tint = Color.White) }, onClick = onClick)
    }
}

@Composable
private fun BuildBanner(finished: Boolean, failed: Boolean, progress: Float, onClick: () -> Unit) {
    val s = LocalStrings.current
    GlassCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).bounceClick(onClick = onClick)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Orbits(48.dp, if (finished) 1f else progress) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    when { failed -> s.failedTitle; finished -> s.readyTitle; else -> s.buildingTitle },
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                )
                Text(s.tapToReturn, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!finished) Text(s.percent((progress * 100).toInt()), style = MaterialTheme.typography.titleMedium, color = Cosmos.coral)
        }
    }
}

@Composable
private fun SourceCard(vm: MainViewModel, src: String, recs: List<CloneRecord>) {
    val s = LocalStrings.current
    val ctx = LocalContext.current
    val label = remember(src, vm.clones) { Apps.label(ctx, src) ?: src }
    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(src, 44.dp, vm.outdated[src])
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(s.copiesCount(recs.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (src in vm.outdated) {
                    Row(
                        Modifier.clip(RoundedCornerShape(50)).background(Brush.horizontalGradient(Cosmos.gradient))
                            .bounceClick { vm.updateAll(src) }.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.Refresh, null, Modifier.size(16.dp), tint = Color.White)
                        Spacer(Modifier.width(6.dp))
                        Text(s.update, color = Color.White, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                recs.forEach { CloneTile(vm, it) }
                if (recs.size < 10) {
                    Column(Modifier.width(66.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            Modifier.size(54.dp)
                                .border(1.5.dp, Brush.linearGradient(Cosmos.gradient), RoundedCornerShape(16.dp))
                                .bounceClick { vm.openEditor(src) },
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Filled.Add, s.newCopy, tint = Cosmos.lilac) }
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
    val isReady = rec.id in vm.readyIds
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) vm.export(rec, uri)
    }
    val t = rememberInfiniteTransition(label = "ready")
    val glow by t.animateFloat(0.4f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "glow")
    Column(Modifier.width(66.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            Box(Modifier.combinedClickable(onClick = { vm.open(rec) }, onLongClick = { menu = true })) {
                CloneIcon(rec, isInstalled, 54.dp, vm::loadCustom, dimmed = !isInstalled && !isReady, version = vm.readyIds)
            }
            if (isReady) {
                Box(
                    Modifier.align(Alignment.BottomEnd).size(16.dp).graphicsLayer { alpha = glow }
                        .clip(CircleShape).background(Cosmos.teal).border(2.dp, MaterialTheme.colorScheme.background, CircleShape),
                )
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (isInstalled) DropdownMenuItem(text = { Text(s.open) }, onClick = { menu = false; vm.launch(rec) })
                DropdownMenuItem(text = { Text(if (isInstalled) s.installAgain else s.install) }, onClick = { menu = false; vm.install(rec) })
                DropdownMenuItem(text = { Text(s.edit) }, onClick = { menu = false; vm.openEditor(rec.sourcePackage, rec.id) })
                DropdownMenuItem(text = { Text(s.export) }, onClick = { menu = false; exportLauncher.launch(vm.exportFileName(rec)) })
                DropdownMenuItem(text = { Text(s.delete) }, onClick = { menu = false; confirmDelete = true })
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(rec.label, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        when {
            isReady -> Text(s.ready, style = MaterialTheme.typography.labelSmall, color = Cosmos.teal, maxLines = 1)
            !isInstalled -> Text(s.notInstalled, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 1)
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

/** Full-screen build progress with orbits and a live percentage; at the end, install buttons. */
@Composable
fun BuildScreen(vm: MainViewModel) {
    val s = LocalStrings.current
    val ses = vm.session
    if (ses == null) {
        LaunchedEffect(Unit) { vm.closeBuild() }
        return
    }
    val ok = ses.finished && ses.error == null
    val current = ses.recs[ses.index.coerceIn(0, ses.recs.size - 1)]
    val collapse by animateFloatAsState(if (ok) 1f else 0f, tween(800), label = "collapse")
    val burst = remember { Animatable(0f) }
    LaunchedEffect(ok) {
        if (ok) { burst.snapTo(0f); burst.animateTo(1f, tween(1100)) }
    }
    val t = rememberInfiniteTransition(label = "build")
    val pulse by t.animateFloat(0.92f, 1.06f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulse")
    val pop by animateFloatAsState(if (ok) 1f else 0.3f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow), label = "pop")

    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { BackButton { vm.closeBuild() } }
        AnimatedContent(
            targetState = when { ses.error != null -> s.failedTitle; ses.finished -> s.readyTitle; else -> s.buildingTitle },
            transitionSpec = { (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { -it } + fadeOut()) },
            label = "title",
        ) { GradientTitle(it) }
        if (ses.recs.size > 1 && !ses.finished) {
            Text(s.itemOf(ses.index + 1, ses.recs.size) + " · " + current.label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) {
            Orbits(300.dp, if (ses.finished) null else ses.progress, collapse)
            SparkBurst(burst.value, 300.dp)
            when {
                ok -> Box(Modifier.graphicsLayer { scaleX = pop; scaleY = pop }) {
                    CloneIcon(current, current.clonePackage in vm.installed, 116.dp, vm::loadCustom, dimmed = false)
                }
                ses.error != null -> Box(Modifier.graphicsLayer { alpha = 0.5f }) { AppIcon(current.sourcePackage, 96.dp) }
                else -> Box(Modifier.graphicsLayer { scaleX = pulse; scaleY = pulse }) { AppIcon(current.sourcePackage, 96.dp) }
            }
        }
        if (!ses.finished) {
            Text(
                s.percent((ses.progress * 100).toInt()),
                style = MaterialTheme.typography.displaySmall.copy(brush = Brush.linearGradient(Cosmos.gradient)),
                fontWeight = FontWeight.Bold, fontSize = 44.sp,
            )
            AnimatedContent(
                targetState = ses.stage,
                transitionSpec = { (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { -it } + fadeOut()) },
                label = "stage",
            ) { st ->
                Text(
                    when (st) {
                        CloneRunner.Stage.READING -> s.stageReading
                        CloneRunner.Stage.BUILDING -> s.stageBuilding
                        CloneRunner.Stage.SIGNING -> s.stageSigning
                        CloneRunner.Stage.INSTALLING -> s.stageInstalling
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        ses.error?.let { err ->
            Text(err, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            GlowButton(s.retry, Modifier.fillMaxWidth()) { vm.retryBuild() }
        }
        if (ok) {
            Spacer(Modifier.height(8.dp))
            Appear(0) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (ses.recs.size == 1) {
                        InstallAction(vm, current, big = true)
                    } else {
                        ses.recs.forEach { r ->
                            GlassCard(Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    CloneIcon(r, r.clonePackage in vm.installed, 44.dp, vm::loadCustom, dimmed = false)
                                    Spacer(Modifier.width(12.dp))
                                    Text(r.label, Modifier.weight(1f), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    InstallAction(vm, r, big = false)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (ses.finished) {
            TextButton(onClick = { vm.closeBuild() }) { Text(s.backHome) }
        }
    }
}

/** Install button for a built copy; once installed it offers "open" and "install again". */
@Composable
private fun InstallAction(vm: MainViewModel, rec: CloneRecord, big: Boolean) {
    val s = LocalStrings.current
    val done = rec.clonePackage in vm.installed && rec.id !in vm.readyIds
    if (big) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (done) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Icon(Icons.Filled.Check, null, tint = Cosmos.teal)
                    Spacer(Modifier.width(6.dp))
                    Text(s.installed, color = Cosmos.teal, fontWeight = FontWeight.Bold)
                }
                GlowButton(s.open, Modifier.fillMaxWidth()) { vm.launch(rec) }
                OutlinedButton(onClick = { vm.install(rec) }, Modifier.fillMaxWidth()) { Text(s.installAgain) }
            } else {
                GlowButton(s.installNow, Modifier.fillMaxWidth()) { vm.install(rec) }
            }
        }
    } else {
        if (done) {
            Icon(Icons.Filled.Check, s.installed, tint = Cosmos.teal)
        } else {
            Box(
                Modifier.clip(RoundedCornerShape(14.dp)).background(Brush.horizontalGradient(Cosmos.gradient))
                    .bounceClick { vm.install(rec) }.padding(horizontal = 18.dp, vertical = 10.dp),
            ) { Text(s.installNow, color = Color.White, fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
fun PickerScreen(vm: MainViewModel, snack: SnackbarHostState) {
    val s = LocalStrings.current
    var query by rememberSaveable { mutableStateOf("") }
    Scaffold(
        containerColor = Color.Transparent,
        topBar = { TopAppBar(title = { GradientTitle(s.pickApp) }, navigationIcon = { BackButton { vm.screen = Screen.Home } }, colors = clearBars()) },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            OutlinedTextField(
                query, { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text(s.search) },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
            )
            val list = vm.apps
            if (list == null) {
                LaunchedEffect(Unit) { vm.loadApps() }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Orbits(180.dp, null) }
            } else {
                val q = query.trim().lowercase()
                val shown = if (q.isEmpty()) list else list.filter { it.label.lowercase().contains(q) || it.pkg.contains(q) }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(shown, key = { _, a -> a.pkg }) { i, a ->
                        Appear(i) {
                            GlassCard(Modifier.fillMaxWidth().bounceClick { vm.openEditor(a.pkg) }) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    AppIcon(a.pkg, 42.dp)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(a.label, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(a.pkg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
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
    val index = remember(sc) { existing?.let { vm.copiesOf(sc.source).indexOf(it) + 1 } ?: (vm.nextIndex(sc.source) ?: 1) }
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
    val bounce = remember { Animatable(1f) }
    LaunchedEffect(preview) { bounce.snapTo(0.85f); bounce.animateTo(1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow)) }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text(if (existing == null) s.newCopyOf(sourceLabel) else s.editCopy, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold) },
                navigationIcon = { BackButton { vm.screen = Screen.Home } },
                colors = clearBars(),
            )
        },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                Orbits(200.dp, null)
                Image(preview, null, Modifier.size(104.dp).graphicsLayer { scaleX = bounce.value; scaleY = bounce.value })
            }
            Text(s.livePreview, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            GlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(label, { label = it }, label = { Text(s.appName) }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp))
                    OutlinedTextField(
                        pkg, { pkg = it.trim() },
                        label = { Text(s.packageName) },
                        singleLine = true,
                        textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                    )
                }
            }
            GlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(s.icon, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        ColorDot(MaterialTheme.colorScheme.surfaceVariant, shownCustom == null && color == null, onClick = {
                            color = null; picked = null; keepCustom = false
                        }) { AppIcon(sc.source, 26.dp) }
                        IconFactory.palette.forEach { c ->
                            ColorDot(Color(c), shownCustom == null && color == c, onClick = { color = c; picked = null; keepCustom = false })
                        }
                    }
                    OutlinedButton(onClick = { gallery.launch("image/*") }, shape = RoundedCornerShape(14.dp)) { Text(s.iconGallery) }
                }
            }
            GlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(s.badge, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Switch(badgeOn, { badgeOn = it })
                    }
                    AnimatedVisibility(badgeOn) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                badgeText, { v -> badgeText = v.filter { it.isDigit() }.take(2) },
                                label = { Text(s.badgeNumber) }, singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                            )
                            Text(s.badgeColor, style = MaterialTheme.typography.bodyMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                IconFactory.badgeColors.forEach { c -> ColorDot(Color(c), badgeColor == c, onClick = { badgeColor = c }) }
                            }
                        }
                    }
                }
            }
            GlowButton(if (existing == null) s.buildInstall else s.rebuildInstall, Modifier.fillMaxWidth()) {
                vm.submit(
                    sc.source, sc.editId,
                    CloneDraft(
                        label = label, pkg = pkg, color = color, custom = picked, keepCustom = keepCustom,
                        badge = if (badgeOn) badgeText.toIntOrNull() ?: -1 else null, badgeColor = badgeColor,
                    ),
                )
            }
            Spacer(Modifier.height(24.dp))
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
        containerColor = Color.Transparent,
        topBar = { TopAppBar(title = { GradientTitle(s.settings) }, navigationIcon = { BackButton { vm.screen = Screen.Home } }, colors = clearBars()) },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Appear(0) {
                GlassCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                    }
                }
            }
            Appear(1) {
                GlassCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SectionTitle(s.keySection)
                        Text(s.keyInfo, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { askBackupPassword = true }) { Text(s.keyBackup) }
                            OutlinedButton(onClick = { restoreLauncher.launch(arrayOf("*/*")) }) { Text(s.keyRestore) }
                        }
                    }
                }
            }
            Appear(2) {
                GlassCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SectionTitle(s.help)
                        Text(s.helpText, style = MaterialTheme.typography.bodyMedium)
                        Text("${s.version} ${vm.versionName()}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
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
