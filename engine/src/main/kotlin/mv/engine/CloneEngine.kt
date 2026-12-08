package mv.engine

import mv.engine.dex.DexScanner
import mv.engine.dex.DexStringPatcher
import mv.engine.res.AxmlDocument
import mv.engine.sign.SigningKey
import mv.engine.sign.V1Signer
import mv.engine.sign.V2Signer
import mv.engine.zip.ZipReader
import mv.engine.zip.ZipWriter
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

class CloneRequest(
    /** Base APK first, then any split APKs. */
    val inputApks: List<File>,
    val newPackage: String,
    /** New app label, or null to keep the original. */
    val label: String?,
    /** New launcher icon (PNG), or null to keep the original. */
    val iconPng: ByteArray?,
    val outDir: File,
)

class CloneResult(val outputApks: List<File>, val oldPackage: String)

class CloneException(message: String) : Exception(message)

/** Turns an installed app's APK(s) into a separately installable, re-signed copy. */
class CloneEngine(private val dexPatcher: DexStringPatcher) {
    enum class Stage { READING, PATCHING, SIGNING }

    fun interface Progress {
        /** [fraction] of the whole job done, 0..1. */
        fun report(stage: Stage, fraction: Float)
    }

    fun clone(req: CloneRequest, key: SigningKey, progress: Progress = Progress { _, _ -> }): CloneResult {
        if (!PackageRule.isValidPackage(req.newPackage)) throw CloneException("invalid package name: ${req.newPackage}")
        if (req.inputApks.isEmpty()) throw CloneException("no input APK")
        req.outDir.mkdirs()
        val readers = req.inputApks.map { ZipReader(it) }
        try {
            val n = readers.size
            progress.report(Stage.READING, 0f)
            val base = readers[0]
            val manifestEntry = base.find(MANIFEST) ?: throw CloneException("base APK has no manifest")
            val baseManifest = base.read(manifestEntry)
            val oldPkg = ManifestPatcher.readPackage(baseManifest)
            if (oldPkg == req.newPackage) throw CloneException("new package equals the original")

            val classNames = HashSet<String>()
            for (r in readers) for (e in r.entries) if (isDex(e.name)) {
                val b = r.read(e)
                if (DexScanner.isDex(b)) classNames.addAll(DexScanner.classNames(b))
            }
            val rule = PackageRule(oldPkg, req.newPackage, classNames)
            val baseResult = ManifestPatcher.patch(baseManifest, req.newPackage, classNames, req.label, isBase = true)
            val total = readers.sumOf { r -> r.entries.sumOf { it.compressedSize } }.coerceAtLeast(1L)
            progress.report(Stage.READING, 0.05f)
            val ctx = Ctx(rule, classNames, baseResult, req, key, baseResult.minSdk < 24, total, progress)

            val usedNames = HashSet<String>()
            val outputs = readers.mapIndexed { i, r ->
                var name = if (i == 0) "base.apk" else req.inputApks[i].name.let { if (it.endsWith(".apk")) it else "$it.apk" }
                while (!usedNames.add(name)) name = "x$name"
                val out = File(req.outDir, name)
                patchOne(ctx, r, i == 0, out) { progress.report(Stage.SIGNING, 0.9f + 0.1f * i / n) }
                out
            }
            progress.report(Stage.SIGNING, 1f)
            return CloneResult(outputs, oldPkg)
        } finally {
            readers.forEach { runCatching { it.close() } }
        }
    }

    private class Ctx(
        val rule: PackageRule,
        val classNames: Set<String>,
        val base: ManifestPatcher.Result,
        val req: CloneRequest,
        val key: SigningKey,
        val v1: Boolean,
        val totalBytes: Long,
        val progress: Progress,
    ) {
        var doneBytes = 0L
        fun advance(bytes: Long) {
            doneBytes += bytes
            progress.report(Stage.PATCHING, 0.05f + 0.85f * doneBytes / totalBytes)
        }
    }

    private fun patchOne(ctx: Ctx, r: ZipReader, isBase: Boolean, out: File, onSign: () -> Unit) {
        val unsigned = File(out.parentFile, out.name + ".unsigned")
        val digests = ArrayList<Pair<String, ByteArray>>()
        val w = ZipWriter(unsigned)
        try {
            fun add(name: String, data: ByteArray, stored: Boolean) {
                if (stored) w.addStored(name, data) else w.addDeflated(name, data)
                if (ctx.v1) digests.add(name to sha256(data))
            }
            fun copy(e: ZipReader.Entry) {
                w.addRaw(r, e)
                if (ctx.v1) digests.add(e.name to r.open(e).use { sha256(it) })
            }
            val iconPaths = ArrayList<String>()
            for (e in r.entries) {
                if (e.isDirectory || w.has(e.name) || V1Signer.isSignatureFile(e.name)) continue
                when {
                    e.name == MANIFEST -> {
                        val bytes = if (isBase) ctx.base.bytes
                        else ManifestPatcher.patch(r.read(e), ctx.rule.newPackage, ctx.classNames, null, isBase = false).bytes
                        add(e.name, bytes, stored = false)
                    }
                    e.name == ARSC -> {
                        val icons = if (ctx.req.iconPng != null) ctx.base.iconIds else emptySet()
                        val res = ArscPatcher.patch(r.read(e), ctx.rule, icons)
                        iconPaths.addAll(res.iconPaths)
                        add(e.name, res.bytes, stored = true)
                    }
                    isDex(e.name) -> {
                        val dex = r.read(e)
                        val map = if (DexScanner.isDex(dex)) {
                            DexScanner.strings(dex).mapNotNull { s -> ctx.rule.map(s)?.let { s to it } }.toMap()
                        } else emptyMap()
                        if (map.isEmpty()) copy(e) else add(e.name, dexPatcher.patch(dex, map), stored = e.method == 0)
                    }
                    e.name.startsWith("res/") && e.name.endsWith(".xml") -> {
                        val b = r.read(e)
                        val patched = if (AxmlDocument.isBinaryXml(b)) runCatching { renameXmlStrings(b, ctx.rule) }.getOrNull() else null
                        if (patched == null) copy(e) else add(e.name, patched, stored = e.method == 0)
                    }
                    else -> copy(e)
                }
                ctx.advance(e.compressedSize)
            }
            val png = ctx.req.iconPng
            if (png != null) for (p in iconPaths) if (!w.has(p)) add(p, png, stored = true)
            if (ctx.v1) for ((name, b) in V1Signer.sign(digests, ctx.key, alsoV2 = true)) w.addDeflated(name, b)
            val written = w.finish()
            w.close()
            onSign()
            V2Signer.sign(unsigned, written.cdOffset, written.cdSize, out, ctx.key)
        } finally {
            runCatching { w.close() }
            unsigned.delete()
        }
    }

    /** Returns the XML with package strings renamed, or null when nothing changed. */
    private fun renameXmlStrings(b: ByteArray, rule: PackageRule): ByteArray? {
        val doc = AxmlDocument.parse(b)
        var changed = false
        for (i in 0 until doc.pool.size) rule.map(doc.pool[i])?.let { doc.pool[i] = it; changed = true }
        return if (changed) doc.toByteArray() else null
    }

    private fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

    private fun sha256(s: InputStream): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        return md.digest()
    }

    companion object {
        const val MANIFEST = "AndroidManifest.xml"
        const val ARSC = "resources.arsc"
        private val DEX = Regex("^classes\\d*\\.dex$")
        fun isDex(name: String) = DEX.matches(name)
    }
}
