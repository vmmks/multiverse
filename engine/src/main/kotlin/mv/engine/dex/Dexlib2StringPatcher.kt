package mv.engine.dex

import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.dexbacked.DexBackedDexFile
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.reference.StringReference
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21c
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction31c
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
import org.jf.dexlib2.rewriter.DexRewriter
import org.jf.dexlib2.rewriter.InstructionRewriter
import org.jf.dexlib2.rewriter.Rewriter
import org.jf.dexlib2.rewriter.RewriterModule
import org.jf.dexlib2.rewriter.Rewriters
import org.jf.dexlib2.writer.io.FileDataStore
import org.jf.dexlib2.writer.pool.DexPool
import java.io.File

/** [DexStringPatcher] backed by dexlib2: rewrites const-string operands and re-writes the dex. */
class Dexlib2StringPatcher(private val tempDir: File) : DexStringPatcher {
    override fun patch(dex: ByteArray, map: Map<String, String>): ByteArray {
        if (map.isEmpty()) return dex
        val api = when (DexScanner.version(dex)) {
            35 -> 23
            37 -> 25
            38 -> 27
            else -> 28
        }
        val input = DexBackedDexFile(Opcodes.forApi(api), dex)
        val module = object : RewriterModule() {
            override fun getInstructionRewriter(rewriters: Rewriters): Rewriter<Instruction> =
                object : InstructionRewriter(rewriters) {
                    override fun rewrite(instruction: Instruction): Instruction {
                        val op = instruction.opcode
                        if ((op == Opcode.CONST_STRING || op == Opcode.CONST_STRING_JUMBO) && instruction is ReferenceInstruction) {
                            val ref = instruction.reference
                            if (ref is StringReference) {
                                val replacement = map[ref.string]
                                if (replacement != null) {
                                    val reg = (instruction as OneRegisterInstruction).registerA
                                    val newRef = ImmutableStringReference(replacement)
                                    return if (op == Opcode.CONST_STRING) {
                                        ImmutableInstruction21c(op, reg, newRef)
                                    } else {
                                        ImmutableInstruction31c(op, reg, newRef)
                                    }
                                }
                            }
                        }
                        return super.rewrite(instruction)
                    }
                }
        }
        val rewritten = DexRewriter(module).dexFileRewriter.rewrite(input)
        val tmp = File.createTempFile("mvdex", ".dex", tempDir)
        try {
            DexPool.writeTo(FileDataStore(tmp), rewritten)
            return tmp.readBytes()
        } finally {
            tmp.delete()
        }
    }
}
