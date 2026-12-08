package mv.engine.res

internal fun ByteArray.u8(o: Int): Int = this[o].toInt() and 0xFF
internal fun ByteArray.u16(o: Int): Int = (this[o].toInt() and 0xFF) or ((this[o + 1].toInt() and 0xFF) shl 8)
internal fun ByteArray.i32(o: Int): Int = u16(o) or (u16(o + 2) shl 16)

internal fun ByteArray.put16(o: Int, v: Int) {
    this[o] = v.toByte()
    this[o + 1] = (v shr 8).toByte()
}

internal fun ByteArray.put32(o: Int, v: Int) {
    put16(o, v and 0xFFFF)
    put16(o + 2, v ushr 16)
}

/** Growable little-endian byte buffer. */
class ByteBuilder(initial: Int = 1024) {
    private var buf = ByteArray(initial)
    var size = 0
        private set

    private fun ensure(extra: Int) {
        if (size + extra > buf.size) {
            var n = buf.size * 2
            while (n < size + extra) n *= 2
            buf = buf.copyOf(n)
        }
    }

    fun u8(v: Int): ByteBuilder { ensure(1); buf[size++] = v.toByte(); return this }
    fun u16(v: Int): ByteBuilder { ensure(2); buf.put16(size, v); size += 2; return this }
    fun u32(v: Int): ByteBuilder { ensure(4); buf.put32(size, v); size += 4; return this }
    fun u64(v: Long): ByteBuilder { u32((v and 0xFFFFFFFFL).toInt()); u32((v ushr 32).toInt()); return this }
    fun bytes(b: ByteArray, off: Int = 0, len: Int = b.size - off): ByteBuilder {
        ensure(len); System.arraycopy(b, off, buf, size, len); size += len; return this
    }
    fun zeros(n: Int): ByteBuilder { ensure(n); size += n; return this }
    fun pad4(): ByteBuilder { while (size % 4 != 0) u8(0); return this }
    fun set32(pos: Int, v: Int) { buf.put32(pos, v) }
    fun set16(pos: Int, v: Int) { buf.put16(pos, v) }
    fun toByteArray(): ByteArray = buf.copyOf(size)
}
