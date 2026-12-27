package com.vmmks.multiverse.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.vmmks.multiverse.data.CloneRecord
import com.vmmks.multiverse.data.Store
import mv.engine.CloneEngine
import mv.engine.CloneException
import mv.engine.CloneRequest
import mv.engine.dex.Dexlib2StringPatcher
import mv.engine.dex.DexStringPoolPatcher
import mv.engine.sign.KeyBackup
import mv.engine.sign.SigningKey
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The device's clone-signing key, created on first use and kept in private storage. */
object KeyManager {
    private fun pk(ctx: Context) = File(ctx.filesDir, "key/key.pk8")
    private fun cert(ctx: Context) = File(ctx.filesDir, "key/cert.der")

    @Volatile private var cached: SigningKey? = null

    @Synchronized
    fun get(ctx: Context): SigningKey {
        cached?.let { return it }
        val p = pk(ctx)
        val c = cert(ctx)
        val key = if (p.exists() && c.exists()) {
            SigningKey.fromEncoded(p.readBytes(), c.readBytes())
        } else {
            SigningKey.generate().also { save(ctx, it) }
        }
        cached = key
        return key
    }

    @Synchronized
    fun save(ctx: Context, key: SigningKey) {
        pk(ctx).parentFile!!.mkdirs()
        pk(ctx).writeBytes(key.pkcs8)
        cert(ctx).writeBytes(key.certificateDer)
        cached = key
    }

    fun export(ctx: Context, password: CharArray): ByteArray = KeyBackup.export(get(ctx), password)

    /** @throws KeyBackup.WrongPasswordException */
    fun import(ctx: Context, data: ByteArray, password: CharArray) = save(ctx, KeyBackup.import(data, password))
}

/** Builds clone APKs for records. */
class CloneRunner(private val ctx: Context, private val store: Store) {
    enum class Stage { READING, BUILDING, SIGNING, INSTALLING }

    fun customBitmap(id: String): Bitmap? {
        val f = store.customIconFile(id)
        return if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
    }

    private fun dir(rec: CloneRecord) = File(Installer.buildRoot(ctx), rec.id)

    /** Identifies the settings an APK set was built with. */
    private fun settingsKey(rec: CloneRecord): String {
        return listOf(rec.clonePackage, rec.label).joinToString("|")
    }

    /** Builds the APK set for [rec]; returns the files, ready to install. They stay until installed. */
    fun build(
        rec: CloneRecord,
        isCancelled: () -> Boolean = { false },
        onProgress: (Stage, Float) -> Unit,
    ): List<File> {
        val ai = Apps.info(ctx, rec.sourcePackage) ?: throw CloneException("source missing")
        val version = Apps.versionCode(ctx, rec.sourcePackage) ?: 0L
        // Copies keep the original app's icon exactly as it is.
        val png: ByteArray? = null
        val outDir = dir(rec)
        outDir.deleteRecursively()
        outDir.mkdirs()
        val apks = Apps.apkFiles(ai)
        // The build holds the unsigned and signed copy side by side; fail early with a
        // clear message instead of filling the disk halfway through a large clone.
        val needed = apks.sumOf { it.length() } * 2 + 32L * 1024 * 1024
        val usable = outDir.usableSpace
        if (usable in 1 until needed) {
            throw CloneException("not enough free space (need about ${needed / (1024 * 1024)} MB)")
        }
        val engine = CloneEngine(DexStringPoolPatcher(Dexlib2StringPatcher(ctx.cacheDir)))
        val res = engine.clone(
            CloneRequest(apks, rec.clonePackage, rec.label, png, outDir),
            KeyManager.get(ctx),
            isCancelled,
        ) { stage, f ->
            onProgress(
                when (stage) {
                    CloneEngine.Stage.READING -> Stage.READING
                    CloneEngine.Stage.PATCHING -> Stage.BUILDING
                    CloneEngine.Stage.SIGNING -> Stage.SIGNING
                },
                f,
            )
        }
        File(outDir, META).writeText(
            JSONObject().put("version", version).put("key", settingsKey(rec)).put("builtAt", System.currentTimeMillis())
                .put("files", JSONArray(res.outputApks.map { it.name })).toString(),
        )
        return res.outputApks
    }

    /** Previously built files for [rec] that still match its settings and the installed original. */
    fun readyFiles(rec: CloneRecord): List<File>? = runCatching {
        val meta = JSONObject(File(dir(rec), META).readText())
        val version = Apps.versionCode(ctx, rec.sourcePackage) ?: return null
        if (meta.getLong("version") != version || meta.getString("key") != settingsKey(rec)) return null
        val names = meta.getJSONArray("files")
        val files = List(names.length()) { File(dir(rec), names.getString(it)) }
        if (files.isEmpty() || files.any { !it.exists() }) null else files
    }.getOrNull()

    /** Drops built files once that exact build is installed. */
    fun cleanupIfInstalled(rec: CloneRecord) {
        runCatching {
            val meta = JSONObject(File(dir(rec), META).readText())
            val info = Apps.packageInfo(ctx, rec.clonePackage) ?: return
            val installedVersion = Apps.versionCode(ctx, rec.clonePackage) ?: return
            if (installedVersion == meta.getLong("version") && info.lastUpdateTime >= meta.getLong("builtAt")) cleanup(rec)
        }
    }

    /** Writes [apks] to [uri]: the APK itself, or a zip of the set (.apks) for split apps. */
    fun export(apks: List<File>, uri: Uri) {
        val out = ctx.contentResolver.openOutputStream(uri) ?: error("cannot open output")
        out.use { os ->
            if (apks.size == 1) {
                apks[0].inputStream().use { it.copyTo(os) }
            } else {
                ZipOutputStream(os).use { z ->
                    for (f in apks) {
                        z.putNextEntry(ZipEntry(f.name))
                        f.inputStream().use { it.copyTo(z) }
                        z.closeEntry()
                    }
                }
            }
        }
    }

    fun cleanup(rec: CloneRecord) {
        dir(rec).deleteRecursively()
    }

    companion object {
        private const val META = "build.json"
    }
}
