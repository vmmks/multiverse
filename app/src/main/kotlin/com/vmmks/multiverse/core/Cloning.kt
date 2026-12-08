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
import mv.engine.sign.KeyBackup
import mv.engine.sign.SigningKey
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

    /** Builds the APK set for [rec]; returns the files, ready to install. */
    fun build(rec: CloneRecord, onStage: (Stage) -> Unit): List<File> {
        val ai = Apps.info(ctx, rec.sourcePackage) ?: throw CloneException("source missing")
        val custom = if (rec.customIcon) customBitmap(rec.id) else null
        val png = if (custom == null && rec.color == null && rec.badge == null) {
            null
        } else {
            IconFactory.toPng(IconFactory.render(Apps.icon(ctx, rec.sourcePackage), custom, rec.color, rec.badge, rec.badgeColor))
        }
        val outDir = File(Installer.buildRoot(ctx), rec.id)
        outDir.deleteRecursively()
        outDir.mkdirs()
        val engine = CloneEngine(Dexlib2StringPatcher(ctx.cacheDir))
        val res = engine.clone(
            CloneRequest(Apps.apkFiles(ai), rec.clonePackage, rec.label, png, outDir),
            KeyManager.get(ctx),
        ) { stage, _, _ ->
            onStage(
                when (stage) {
                    CloneEngine.Stage.READING -> Stage.READING
                    CloneEngine.Stage.PATCHING -> Stage.BUILDING
                    CloneEngine.Stage.SIGNING -> Stage.SIGNING
                }
            )
        }
        return res.outputApks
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
        File(Installer.buildRoot(ctx), rec.id).deleteRecursively()
    }
}
