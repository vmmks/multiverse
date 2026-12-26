package com.vmmks.multiverse

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vmmks.multiverse.core.AppEntry
import com.vmmks.multiverse.core.Apps
import com.vmmks.multiverse.core.BuildService
import com.vmmks.multiverse.core.CloneRunner
import com.vmmks.multiverse.core.Installer
import com.vmmks.multiverse.core.KeyManager
import com.vmmks.multiverse.core.Updates
import com.vmmks.multiverse.data.CloneRecord
import com.vmmks.multiverse.data.Prefs
import com.vmmks.multiverse.data.Store
import com.vmmks.multiverse.ui.Strings
import com.vmmks.multiverse.ui.stringsFor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mv.engine.PackageRule
import mv.engine.sign.KeyBackup
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

sealed interface Screen {
    data object Home : Screen
    data object Picker : Screen
    data object Settings : Screen
    data object Build : Screen
    /** New copy of [source] (when [editId] is null) or edit of an existing record. */
    data class Editor(val source: String, val editId: String?) : Screen
}

/** What the editor submits. */
data class CloneDraft(
    val label: String,
    val pkg: String,
    val color: Int?,
    val custom: Bitmap?,
    val keepCustom: Boolean,
    val badge: Int?,
    val badgeColor: Int,
)

/** Progress of building one or more copies; stays after it finishes so the install buttons remain. */
data class BuildSession(
    val recs: List<CloneRecord>,
    val index: Int = 0,
    val stage: CloneRunner.Stage = CloneRunner.Stage.READING,
    /** 0..1 over all copies. */
    val progress: Float = 0f,
    /** Record id → built APK files. */
    val ready: Map<String, List<File>> = emptyMap(),
    val error: String? = null,
    val finished: Boolean = false,
    val startedAt: Long = System.currentTimeMillis(),
)

/** One request to open the phone's installer; [nonce] makes repeated presses distinct. */
data class InstallRequest(val rec: CloneRecord, val files: List<File>, val nonce: Long)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx = app.applicationContext
    val prefs = Prefs(ctx)
    val store = Store(ctx)
    val runner = CloneRunner(ctx, store)

    var screen by mutableStateOf<Screen>(Screen.Home)
    var lang by mutableStateOf(prefs.lang)
        private set
    var dark by mutableStateOf(prefs.dark)
        private set
    var showSystem by mutableStateOf(prefs.showSystem)
        private set

    var clones by mutableStateOf<List<CloneRecord>>(emptyList())
        private set
    var installed by mutableStateOf<Set<String>>(emptySet())
        private set
    var outdated by mutableStateOf<Map<String, Long>>(emptyMap())
        private set
    /** Records whose built APKs are waiting to be installed. */
    var readyIds by mutableStateOf<Set<String>>(emptySet())
        private set
    var apps by mutableStateOf<List<AppEntry>?>(null)
        private set

    var session by mutableStateOf<BuildSession?>(null)
        private set
    var cancelling by mutableStateOf(false)
        private set
    private val cancelFlag = AtomicBoolean(false)
    var installRequest by mutableStateOf<InstallRequest?>(null)
        private set

    /** Progress text for exports; null when idle. */
    var busy by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)
    var needInstallPermission by mutableStateOf(false)
    var showBackupPrompt by mutableStateOf(false)

    val s: Strings get() = stringsFor(lang)
    val building: Boolean get() = session?.finished == false

    init {
        refresh()
    }

    fun setLanguage(v: String) { prefs.lang = v; lang = v }
    fun setDarkTheme(v: Boolean) { prefs.dark = v; dark = v }
    fun setShowSystemApps(v: Boolean) { prefs.showSystem = v; showSystem = v; apps = null; loadApps() }

    private class Snapshot(val list: List<CloneRecord>, val installed: Set<String>, val outdated: Map<String, Long>, val ready: Set<String>)

    fun refresh() {
        viewModelScope.launch {
            val snap = withContext(Dispatchers.IO) {
                for (r in store.all()) {
                    val v = Apps.versionCode(ctx, r.clonePackage) ?: continue
                    if (v != r.sourceVersionCode) store.upsert(r.copy(sourceVersionCode = v))
                    runner.cleanupIfInstalled(r)
                }
                val l = store.all()
                val inst = l.map { it.clonePackage }.filter { Apps.isInstalled(ctx, it) }.toSet()
                val ready = l.filter { runner.readyFiles(it) != null }.map { it.id }.toSet()
                Snapshot(l, inst, Updates.outdatedSources(ctx, l), ready)
            }
            clones = snap.list
            installed = snap.installed
            outdated = snap.outdated
            readyIds = snap.ready
        }
    }

    fun loadApps() {
        viewModelScope.launch {
            val exclude = clones.map { it.clonePackage }.toSet()
            apps = withContext(Dispatchers.IO) { Apps.list(ctx, showSystem, exclude) }
        }
    }

    fun copiesOf(source: String) = clones.filter { it.sourcePackage == source }

    fun nextIndex(source: String): Int? {
        val used = copiesOf(source).size
        return if (used >= 10) null else used + 1
    }

    fun defaultPackage(source: String): String {
        var n = nextIndex(source) ?: 1
        val taken = clones.map { it.clonePackage }.toSet()
        while (true) {
            val p = "$source.mv$n"
            if (p !in taken && !Apps.isInstalled(ctx, p)) return p
            n++
        }
    }

    fun openEditor(source: String, editId: String? = null) {
        if (editId == null && nextIndex(source) == null) {
            message = s.limitReached
            return
        }
        screen = Screen.Editor(source, editId)
    }

    fun validate(source: String, editId: String?, d: CloneDraft): String? {
        if (d.label.isBlank()) return s.labelEmpty
        if (!PackageRule.isValidPackage(d.pkg)) return s.pkgInvalid
        if (d.pkg == source) return s.pkgSame
        val existing = clones.firstOrNull { it.id == editId }
        if (existing?.clonePackage != d.pkg) {
            if (clones.any { it.clonePackage == d.pkg } || Apps.isInstalled(ctx, d.pkg)) return s.pkgTaken
        }
        if (d.badge != null && d.badge !in 1..99) return s.badgeInvalid
        return null
    }

    fun submit(source: String, editId: String?, d: CloneDraft) {
        if (building) return
        val err = validate(source, editId, d)
        if (err != null) { message = err; return }
        val old = clones.firstOrNull { it.id == editId }
        val id = old?.id ?: UUID.randomUUID().toString()
        val custom = d.custom
        if (custom != null) {
            store.customIconFile(id).outputStream().use { custom.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } else if (!d.keepCustom) {
            store.customIconFile(id).delete()
        }
        val rec = CloneRecord(
            id = id, sourcePackage = source, clonePackage = d.pkg, label = d.label.trim(),
            color = d.color, customIcon = custom != null || (d.keepCustom && store.customIconFile(id).exists()),
            badge = d.badge, badgeColor = d.badgeColor,
            sourceVersionCode = old?.sourceVersionCode ?: 0, createdAt = old?.createdAt ?: System.currentTimeMillis(),
        )
        startBuild(listOf(rec))
    }

    fun updateAll(source: String) = startBuild(copiesOf(source))

    /** Builds the copies on the build screen; afterwards each one gets an install button. */
    fun startBuild(recs: List<CloneRecord>) {
        if (building || recs.isEmpty()) return
        cancelFlag.set(false)
        cancelling = false
        session = BuildSession(recs)
        screen = Screen.Build
        BuildService.start(ctx, recs.first().label)
        viewModelScope.launch {
            try {
                val n = recs.size
                for ((i, rec) in recs.withIndex()) {
                    session = session?.copy(index = i)
                    if (Apps.versionCode(ctx, rec.sourcePackage) == null) {
                        session = session?.copy(error = s.sourceMissing, finished = true)
                        return@launch
                    }
                    var last = -1f
                    var lastPercent = -1
                    val files = try {
                        withContext(Dispatchers.IO) {
                            runner.build(rec, { cancelFlag.get() }) { st, f ->
                                val overall = (i + f) / n
                                if (overall - last >= 0.004f || f >= 1f) {
                                    last = overall
                                    session = session?.copy(stage = st, progress = overall)
                                    val percent = (overall * 100).toInt()
                                    if (percent != lastPercent) {
                                        lastPercent = percent
                                        BuildService.update(rec.label, percent)
                                    }
                                }
                            }
                        }
                    } catch (e: Throwable) {
                        session = if (cancelFlag.get()) {
                            session?.copy(error = s.buildCancelled, finished = true)
                        } else {
                            session?.copy(error = s.buildFailed(e.message ?: e.javaClass.simpleName), finished = true)
                        }
                        refresh()
                        return@launch
                    }
                    withContext(Dispatchers.IO) { store.upsert(rec) }
                    val cur = session ?: return@launch
                    session = cur.copy(ready = cur.ready + (rec.id to files), progress = (i + 1f) / n)
                }
                session = session?.copy(finished = true, progress = 1f)
                refresh()
            } finally {
                cancelling = false
                BuildService.stop(ctx)
            }
        }
    }

    /** Asks the running build to stop; the engine checks between entries and stages. */
    fun cancelBuild() {
        if (!building) return
        cancelling = true
        cancelFlag.set(true)
    }

    fun retryBuild() {
        val recs = session?.recs ?: return
        session = null
        startBuild(recs)
    }

    fun closeBuild() {
        if (session?.finished == true) session = null
        screen = Screen.Home
    }

    /** Opens the phone's installer for [rec], building first when nothing is ready. */
    fun install(rec: CloneRecord) {
        if (!Installer.canInstall(ctx)) { needInstallPermission = true; return }
        viewModelScope.launch {
            val files = session?.ready?.get(rec.id)?.takeIf { f -> f.all { it.exists() } }
                ?: withContext(Dispatchers.IO) { runner.readyFiles(rec) }
            if (files != null) {
                installRequest = InstallRequest(rec, files, System.nanoTime())
            } else {
                startBuild(listOf(rec))
            }
        }
    }

    fun consumeInstallRequest() { installRequest = null }

    /** The installer screen closed: read back what happened. */
    fun onInstallerClosed(pkg: String) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { Apps.isInstalled(ctx, pkg) }
            refresh()
            if (ok && !prefs.backupPrompted) {
                prefs.backupPrompted = true
                showBackupPrompt = true
            }
        }
    }

    fun onInstallFailed(reason: String?) { message = s.installFailed(reason ?: "") }

    fun export(rec: CloneRecord, uri: Uri) {
        if (busy != null) return
        viewModelScope.launch {
            try {
                busy = s.percent(0)
                withContext(Dispatchers.IO) {
                    val files = runner.readyFiles(rec) ?: runner.build(rec) { _, f -> busy = s.percent((f * 100).toInt()) }
                    runner.export(files, uri)
                }
                refresh()
                message = s.exportDone
            } catch (e: Throwable) {
                message = s.buildFailed(e.message ?: e.javaClass.simpleName)
            } finally {
                busy = null
            }
        }
    }

    fun exportFileName(rec: CloneRecord): String {
        val ai = Apps.info(ctx, rec.sourcePackage)
        val split = (ai?.splitSourceDirs?.size ?: 0) > 0
        val safe = rec.label.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        return if (split) "$safe.apks" else "$safe.apk"
    }

    /** Tapping a copy: open it when installed and current, otherwise install it. */
    fun open(rec: CloneRecord) {
        val current = rec.clonePackage in installed && rec.sourcePackage !in outdated && rec.id !in readyIds
        val i = if (current) ctx.packageManager.getLaunchIntentForPackage(rec.clonePackage) else null
        if (i != null) ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) else install(rec)
    }

    fun launch(rec: CloneRecord) {
        ctx.packageManager.getLaunchIntentForPackage(rec.clonePackage)?.let {
            ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** Removes the record; returns the uninstall intent when the copy is still installed. */
    fun delete(rec: CloneRecord): Intent? {
        store.remove(rec.id)
        runner.cleanup(rec)
        refresh()
        return if (Apps.isInstalled(ctx, rec.clonePackage)) {
            Intent(Intent.ACTION_DELETE, Uri.parse("package:" + rec.clonePackage))
        } else null
    }

    fun loadCustom(rec: CloneRecord?): Bitmap? = rec?.takeIf { it.customIcon }?.let { runner.customBitmap(it.id) }

    fun decodePicked(uri: Uri): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }.getOrNull()

    fun backupKey(uri: Uri, password: String) {
        viewModelScope.launch {
            message = try {
                withContext(Dispatchers.IO) {
                    val data = KeyManager.export(ctx, password.toCharArray())
                    ctx.contentResolver.openOutputStream(uri)!!.use { it.write(data) }
                }
                s.backupDone
            } catch (e: Throwable) {
                e.message ?: e.javaClass.simpleName
            }
        }
    }

    fun restoreKey(uri: Uri, password: String) {
        viewModelScope.launch {
            message = try {
                withContext(Dispatchers.IO) {
                    val data = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                    KeyManager.import(ctx, data, password.toCharArray())
                }
                s.restoreDone
            } catch (e: KeyBackup.WrongPasswordException) {
                s.wrongPassword
            } catch (e: Throwable) {
                s.wrongPassword
            }
        }
    }

    fun permissionIntent(): Intent = Installer.permissionIntent(ctx)

    fun versionName(): String = BuildConfig.VERSION_NAME
}
