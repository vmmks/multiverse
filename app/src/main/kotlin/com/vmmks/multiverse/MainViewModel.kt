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

sealed interface Screen {
    data object Home : Screen
    data object Picker : Screen
    data object Settings : Screen
    /** New copy of [source] (when [editId] is null) or edit of an existing record. */
    data class Editor(val source: String, val editId: String?) : Screen
}

/** A built copy waiting for the phone's installer. */
data class InstallJob(val rec: CloneRecord, val files: List<File>, val version: Long, val queuedAt: Long)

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
    var apps by mutableStateOf<List<AppEntry>?>(null)
        private set

    /** Progress text while building/installing; null when idle. */
    var busy by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)
    var needInstallPermission by mutableStateOf(false)
    /** Built copies handed to the system installer one after another. */
    var installQueue by mutableStateOf<List<InstallJob>>(emptyList())
        private set
    var showBackupPrompt by mutableStateOf(false)

    val s: Strings get() = stringsFor(lang)

    init {
        refresh()
    }

    fun setLanguage(v: String) { prefs.lang = v; lang = v }
    fun setDarkTheme(v: Boolean) { prefs.dark = v; dark = v }
    fun setShowSystemApps(v: Boolean) { prefs.showSystem = v; showSystem = v; apps = null; loadApps() }

    fun refresh() {
        viewModelScope.launch {
            val (list, inst, out) = withContext(Dispatchers.IO) {
                // Copies installed from a newer build record the version they now have.
                for (r in store.all()) {
                    val v = Apps.versionCode(ctx, r.clonePackage) ?: continue
                    if (v != r.sourceVersionCode) store.upsert(r.copy(sourceVersionCode = v))
                }
                val l = store.all()
                Triple(l, l.map { it.clonePackage }.filter { Apps.isInstalled(ctx, it) }.toSet(), Updates.outdatedSources(ctx, l))
            }
            clones = list
            installed = inst
            outdated = out
        }
    }

    fun loadApps() {
        viewModelScope.launch {
            val exclude = clones.map { it.clonePackage }.toSet()
            apps = withContext(Dispatchers.IO) { Apps.list(ctx, showSystem, exclude) }
        }
    }

    fun copiesOf(source: String) = clones.filter { it.sourcePackage == source }

    /** Smallest free copy number (1..10) for [source], or null when the limit is reached. */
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

    /** Validation error for the editor fields, or null when they are fine. */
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
        // A changed package means a new app; uninstalling the old one is up to the user.
        buildAndInstall(listOf(rec)) { screen = Screen.Home }
    }

    fun updateAll(source: String) = buildAndInstall(copiesOf(source)) {}

    fun install(rec: CloneRecord) = buildAndInstall(listOf(rec)) {}

    private fun buildAndInstall(recs: List<CloneRecord>, onFirstBuilt: () -> Unit) {
        if (busy != null || recs.isEmpty()) return
        if (!Installer.canInstall(ctx)) { needInstallPermission = true; return }
        viewModelScope.launch {
            val jobs = ArrayList<InstallJob>()
            for (rec in recs) {
                val version = Apps.versionCode(ctx, rec.sourcePackage)
                if (version == null) { message = s.sourceMissing; break }
                val files = try {
                    withContext(Dispatchers.IO) { runner.build(rec) { st -> busy = stageText(st) } }
                } catch (e: Throwable) {
                    message = s.buildFailed(e.message ?: e.javaClass.simpleName)
                    break
                }
                withContext(Dispatchers.IO) { store.upsert(rec) }
                jobs.add(InstallJob(rec, files, version, System.currentTimeMillis()))
                if (jobs.size == 1) { onFirstBuilt(); refresh() }
            }
            busy = null
            installQueue = installQueue + jobs
        }
    }

    /** Called when the system installer for the first queued job has closed. */
    fun onInstallerClosed() {
        val job = installQueue.firstOrNull() ?: return
        installQueue = installQueue.drop(1)
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                val info = Apps.packageInfo(ctx, job.rec.clonePackage)
                runner.cleanup(job.rec)
                info != null && info.lastUpdateTime >= job.queuedAt - 2000
            }
            message = if (ok) s.installed else s.installCancelled
            if (ok && !prefs.backupPrompted) {
                prefs.backupPrompted = true
                showBackupPrompt = true
            }
            refresh()
        }
    }

    /** A split install could not even start. */
    fun onInstallerFailed(reason: String?) {
        val job = installQueue.firstOrNull() ?: return
        installQueue = installQueue.drop(1)
        runner.cleanup(job.rec)
        message = s.installFailed(reason ?: "")
    }

    private fun stageText(st: CloneRunner.Stage) = when (st) {
        CloneRunner.Stage.READING -> s.stageReading
        CloneRunner.Stage.BUILDING -> s.stageBuilding
        CloneRunner.Stage.SIGNING -> s.stageSigning
        CloneRunner.Stage.INSTALLING -> s.stageInstalling
    }

    fun export(rec: CloneRecord, uri: Uri) {
        if (busy != null) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val files = runner.build(rec) { st -> busy = stageText(st) }
                    runner.export(files, uri)
                    runner.cleanup(rec)
                }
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

    fun open(rec: CloneRecord) {
        val i = ctx.packageManager.getLaunchIntentForPackage(rec.clonePackage)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (i != null) ctx.startActivity(i) else install(rec)
    }

    /** Removes the record; returns the uninstall intent when the copy is still installed. */
    fun delete(rec: CloneRecord): Intent? {
        store.remove(rec.id)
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
