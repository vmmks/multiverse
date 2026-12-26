package mv.engine.cli

import mv.engine.CloneEngine
import mv.engine.CloneRequest
import mv.engine.dex.Dexlib2StringPatcher
import mv.engine.dex.FastDexStringPatcher
import mv.engine.sign.KeyBackup
import mv.engine.sign.SigningKey
import java.io.File
import kotlin.system.exitProcess

/**
 * Command-line clone, used by CI:
 * `Main <outDir> <newPackage> <label|-> [--icon file.png] [--key file.mvk] <base.apk> [split.apk ...]`
 * The key file is created on first use (password "multiverse").
 */
fun main(args: Array<String>) {
    if (args.size < 4) {
        System.err.println("usage: <outDir> <newPackage> <label|-> [--icon png] [--key file] <apk...>")
        exitProcess(2)
    }
    val out = File(args[0])
    val pkg = args[1]
    val label = args[2].takeIf { it != "-" }
    var icon: ByteArray? = null
    var keyFile: File? = null
    val apks = ArrayList<File>()
    var i = 3
    while (i < args.size) {
        when (args[i]) {
            "--icon" -> { icon = File(args[i + 1]).readBytes(); i += 2 }
            "--key" -> { keyFile = File(args[i + 1]); i += 2 }
            else -> { apks.add(File(args[i])); i++ }
        }
    }
    val pw = "multiverse".toCharArray()
    val key = keyFile?.let { f ->
        if (f.exists()) KeyBackup.import(f.readBytes(), pw)
        else SigningKey.generate().also { f.writeBytes(KeyBackup.export(it, pw)) }
    } ?: SigningKey.generate()
    out.mkdirs()
    val started = System.currentTimeMillis()
    val res = CloneEngine(FastDexStringPatcher(Dexlib2StringPatcher(out))).clone(CloneRequest(apks, pkg, label, icon, out), key) { stage, f ->
        val pct = (f * 100).toInt()
        if (pct % 10 == 0) println("$stage $pct%")
    }
    println("cloned ${res.oldPackage} -> $pkg in ${System.currentTimeMillis() - started} ms")
    res.outputApks.forEach { println(it.absolutePath) }
}
