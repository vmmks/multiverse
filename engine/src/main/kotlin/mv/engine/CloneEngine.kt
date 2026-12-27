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
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.Semaphore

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

/**
 * Turns an installed app's APK(s) into a separately installable, re-signed copy.
 *
 * Entry patching (dex renaming, resources, binary XML) runs in parallel across CPU cores
 * in bounded windows, while the output zip is still written sequentially in the original
 * entry order. Raw entries are copied compressed, never recompressed. Progress is weighted
 * by estimated patching cost, not compressed size, so the percentage tracks real work.
 */
class CloneEngine(
    private val dexPatcher: DexStringPatcher,
    private val threads: Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 6),
) {
    /**
     * Dex rewriting is the memory-heavy step (a full object model per dex), so at most two
     * dexes are rewritten at once even when more patching threads are available; everything
     * else (XML, resources, scanning) uses the full pool.
     */
    private val dexGate = Semaphore(2)

    enum class Stage { READING, PATCHING, SIGNING }

    fun interface Progress {
        /** [fraction] of the whole job done, 0..1. */
        fun report(stage: Stage, fraction: Float)
    }

    fun clone(
        req: CloneRequest,
        key: SigningKey,
        isCancelled: () -> Boolean = { false },
        progress: Progress = Progress { _, _ -> },
    ): CloneResult {
        if (!PackageRule.isValidPackage(req.newPackage)) throw CloneException("invalid package name: ${req.newPackage}")
        if (req.inputApks.isEmpty()) throw CloneException("no input APK")
        req.outDir.mkdirs()
        val readers = req.inputApks.map { ZipReader(it) }
        val pool: ExecutorService? = if (threads > 1) Executors.newFixedThreadPool(threads) else null
        try {
            val n = readers.size
            progress.report(Stage.READING, 0f)
            val base = readers[0]
            val manifestEntry = base.find(MANIFEST) ?: throw CloneException("base APK has no manifest")
            val baseManifest = base.read(manifestEntry)
            val oldPkg = ManifestPatcher.readPackage(baseManifest)
            if (oldPkg == req.newPackage) throw CloneException("new package equals the original")

            val classNames = scanClassNames(readers, pool, isCancelled)
            val rule = PackageRule(oldPkg, req.newPackage, classNames)
            val baseResult = ManifestPatcher.patch(baseManifest, req.newPackage, classNames, req.label, isBase = true)
            val totalWeight = readers.sumOf { r -> keptEntries(r).sumOf { weight(it) } }.coerceAtLeast(1L)
            progress.report(Stage.READING, 0.05f)
            val ctx = Ctx(rule, classNames, baseResult, req, key, baseResult.minSdk < 24, totalWeight, progress, pool, isCancelled)

            val usedNames = HashSet<String>()
            val outputs = readers.mapIndexed { i, r ->
                checkCancelled(isCancelled)
                var name = if (i == 0) "base.apk" else req.inputApks[i].name.let { if (it.endsWith(".apk")) it else "$it.apk" }
                while (!usedNames.add(name)) name = "x$name"
                val out = File(req.outDir, name)
                patchOne(ctx, r, i == 0, out) { progress.report(Stage.SIGNING, 0.9f + 0.1f * i / n) }
                out
            }
            progress.report(Stage.SIGNING, 1f)
            return CloneResult(outputs, oldPkg)
        } finally {
            pool?.shutdownNow()
            readers.forEach { runCatching { it.close() } }
        }
    }

    /** Class names from every dex of every APK, scanned in parallel. */
    private fun scanClassNames(
        readers: List<ZipReader>,
        pool: ExecutorService?,
        isCancelled: () -> Boolean,
    ): Set<String> {
        val jobs = ArrayList<Pair<ZipReader, ZipReader.Entry>>()
        for (r in readers) for (e in r.entries) if (isDex(e.name)) jobs.add(r to e)
        fun scan(r: ZipReader, e: ZipReader.Entry): Set<String> {
            checkCancelled(isCancelled)
            val fork = r.fork()
            try {
                val b = fork.read(e)
                return if (DexScanner.isDex(b)) DexScanner.classNames(b) else emptySet()
            } finally {
                fork.close()
            }
        }
        val out = HashSet<String>()
        if (pool == null || jobs.size <= 1) {
            for ((r, e) in jobs) out.addAll(scan(r, e))
        } else {
            val futures = jobs.map { (r, e) -> pool.submit(Callable { scan(r, e) }) }
            for (f in futures) out.addAll(await(f))
        }
        return out
    }

    /** Entries that survive into the clone: no directories, duplicates or old signatures. */
    private fun keptEntries(r: ZipReader): List<ZipReader.Entry> {
        val seen = HashSet<String>()
        return r.entries.filter { e -> !e.isDirectory && seen.add(e.name) && !V1Signer.isSignatureFile(e.name) }
    }

    /** Estimated patching cost of an entry; raw copies cost their compressed size. */
    private fun weight(e: ZipReader.Entry): Long = when {
        isDex(e.name) -> e.size * 4 + 4096
        e.name == ARSC -> e.size * 2 + 4096
        e.name == MANIFEST -> e.size * 2 + 1024
        e.name.startsWith("res/") && e.name.endsWith(".xml") -> e.size * 2 + 1024
        else -> e.compressedSize + 256
    }

    private class Ctx(
        val rule: PackageRule,
        val classNames: Set<String>,
        val base: ManifestPatcher.Result,
        val req: CloneRequest,
        val key: SigningKey,
        val v1: Boolean,
        val totalWeight: Long,
        val progress: Progress,
        val pool: ExecutorService?,
        val isCancelled: () -> Boolean,
    ) {
        private var doneWeight = 0L
        fun advance(w: Long) {
            val fraction: Float
            synchronized(this) {
                doneWeight += w
                fraction = (0.05f + 0.85f * doneWeight / totalWeight).coerceAtMost(0.9f)
            }
            progress.report(Stage.PATCHING, fraction)
        }
    }

    /** A patched entry ready to write; null means copy the raw compressed entry. */
    private class Patched(val bytes: ByteArray, val stored: Boolean, val iconPaths: List<String> = emptyList())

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
            val entries = keptEntries(r)
            var start = 0
            while (start < entries.size) {
                checkCancelled(ctx.isCancelled)
                // One window of entries: patch in parallel, write in original order.
                // The window bounds how much patched data is held in memory at once.
                var end = start
                var windowBytes = 0L
                while (end < entries.size && end - start < MAX_WINDOW_ENTRIES) {
                    val e = entries[end]
                    if (isPatchable(e)) {
                        if (end > start && windowBytes + e.size > MAX_WINDOW_BYTES) break
                        windowBytes += e.size
                    }
                    end++
                }
                val window = entries.subList(start, end)
                val futures: List<Future<Patched?>?> = window.map { e ->
                    if (!isPatchable(e)) {
                        null
                    } else if (ctx.pool == null) {
                        DoneFuture(patchEntry(ctx, r, e, isBase))
                    } else {
                        ctx.pool.submit(Callable { patchEntry(ctx, r, e, isBase) })
                    }
                }
                for ((e, future) in window.zip(futures)) {
                    checkCancelled(ctx.isCancelled)
                    val patched = future?.let { await(it) }
                    if (patched == null) {
                        copy(e)
                    } else {
                        iconPaths.addAll(patched.iconPaths)
                        add(e.name, patched.bytes, patched.stored)
                    }
                    ctx.advance(weight(e))
                }
                start = end
            }
            val png = ctx.req.iconPng
            if (png != null) for (p in iconPaths) if (!w.has(p)) add(p, png, stored = true)
            if (ctx.v1) for ((name, b) in V1Signer.sign(digests, ctx.key, alsoV2 = true)) w.addDeflated(name, b)
            val written = w.finish()
            w.close()
            checkCancelled(ctx.isCancelled)
            onSign()
            V2Signer.sign(unsigned, written.cdOffset, written.cdSize, out, ctx.key)
        } finally {
            runCatching { w.close() }
            unsigned.delete()
        }
    }

    private fun isPatchable(e: ZipReader.Entry): Boolean =
        e.name == MANIFEST || e.name == ARSC || isDex(e.name) ||
            (e.name.startsWith("res/") && e.name.endsWith(".xml"))

    /** Patches one entry on a forked reader; null means the raw entry can be copied as-is. */
    private fun patchEntry(ctx: Ctx, r: ZipReader, e: ZipReader.Entry, isBase: Boolean): Patched? {
        checkCancelled(ctx.isCancelled)
        val fork = r.fork()
        try {
            return when {
                e.name == MANIFEST -> {
                    val bytes = if (isBase) ctx.base.bytes
                    else ManifestPatcher.patch(fork.read(e), ctx.rule.newPackage, ctx.classNames, null, isBase = false).bytes
                    Patched(bytes, stored = false)
                }
                e.name == ARSC -> {
                    val icons = if (ctx.req.iconPng != null) ctx.base.iconIds else emptySet()
                    val res = ArscPatcher.patch(fork.read(e), ctx.rule, icons)
                    Patched(res.bytes, stored = true, iconPaths = res.iconPaths)
                }
                isDex(e.name) -> {
                    val dex = fork.read(e)
                    if (!DexScanner.isDex(dex)) return null
                    val map = DexScanner.mapStrings(dex) { ctx.rule.map(it) }
                    if (map.isEmpty()) {
                        null
                    } else {
                        dexGate.acquire()
                        try {
                            checkCancelled(ctx.isCancelled)
                            Patched(dexPatcher.patch(dex, map), stored = e.method == 0)
                        } finally {
                            dexGate.release()
                        }
                    }
                }
                else -> { // res/*.xml
                    val b = fork.read(e)
                    if (!AxmlDocument.isBinaryXml(b)) return null
                    // Fast path: the old package name cannot be renamed in this file if it
                    // does not literally occur in either string-pool encoding.
                    if (!containsPackage(b, ctx.rule.oldPackage)) return null
                    val patched = runCatching { renameXmlStrings(b, ctx.rule) }.getOrNull() ?: return null
                    Patched(patched, stored = e.method == 0)
                }
            }
        } finally {
            fork.close()
        }
    }

    /** True when [pkg] occurs in [b] as UTF-8/ASCII or as UTF-16LE (the two pool encodings). */
    private fun containsPackage(b: ByteArray, pkg: String): Boolean {
        val utf8 = pkg.toByteArray(Charsets.UTF_8)
        if (indexOf(b, utf8) >= 0) return true
        val utf16 = ByteArray(pkg.length * 2)
        for (i in pkg.indices) {
            utf16[2 * i] = pkg[i].code.toByte()
            utf16[2 * i + 1] = (pkg[i].code shr 8).toByte()
        }
        return indexOf(b, utf16) >= 0
    }

    private fun indexOf(b: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || needle.size > b.size) return -1
        val first = needle[0]
        outer@ for (i in 0..b.size - needle.size) {
            if (b[i] != first) continue
            for (j in 1 until needle.size) if (b[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    /** Returns the XML with package strings renamed, or null when nothing changed. */
    private fun renameXmlStrings(b: ByteArray, rule: PackageRule): ByteArray? {
        val doc = AxmlDocument.parse(b)
        var changed = false
        for (i in 0 until doc.pool.size) rule.map(doc.pool[i])?.let { doc.pool[i] = it; changed = true }
        return if (changed) doc.toByteArray() else null
    }

    private fun checkCancelled(isCancelled: () -> Boolean) {
        if (isCancelled()) throw CloneException("cancelled")
    }

    private fun <T> await(f: Future<T>): T = try {
        f.get()
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw CloneException("cancelled")
    }

    private class DoneFuture<T>(private val value: T) : Future<T> {
        override fun cancel(mayInterruptIfRunning: Boolean) = false
        override fun isCancelled() = false
        override fun isDone() = true
        override fun get(): T = value
        override fun get(timeout: Long, unit: java.util.concurrent.TimeUnit): T = value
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
        private const val MAX_WINDOW_BYTES = 64L * 1024 * 1024
        private const val MAX_WINDOW_ENTRIES = 512
        private val DEX = Regex("^classes\\d*\\.dex$")
        fun isDex(name: String) = DEX.matches(name)
    }
}
