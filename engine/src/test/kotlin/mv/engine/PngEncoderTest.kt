package mv.engine

import org.junit.Assert.assertEquals
import org.junit.Test
import javax.imageio.ImageIO

class PngEncoderTest {
    @Test fun decodesBackToSamePixels() {
        val w = 5; val h = 3
        val px = IntArray(w * h) { i -> if (i % 2 == 0) 0x801D9E75.toInt() else 0xFFD85A30.toInt() }
        val img = ImageIO.read(PngEncoder.encode(w, h, px).inputStream())
        assertEquals(w, img.width); assertEquals(h, img.height)
        for (y in 0 until h) for (x in 0 until w) assertEquals(px[y * w + x], img.getRGB(x, y))
    }
}
