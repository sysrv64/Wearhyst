// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearopt.android

import android.os.Build
import org.junit.Assert.*
import org.junit.Test
import studio.sysrv.wearopt.ResourceEncoding
import studio.sysrv.wearopt.Tuck
import studio.sysrv.wearopt.TuckOptions
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Actual Android BitmapFactory / Bitmap.compress tests for API26 and API30+.
 * Run connectedAndroidTest on a real phone/device; host JVM cannot execute Android stubs.
 */
class AndroidTuckTest {
    private val width = 96
    private val height = 80

    private fun chunk(type: String, data: ByteArray): ByteArray {
        val tag = type.toByteArray(Charsets.US_ASCII)
        return ByteBuffer.allocate(data.size + 12).putInt(data.size).put(tag).put(data)
            .putInt(CRC32().apply { update(tag); update(data) }.value.toInt()).array()
    }

    // Construct straight RGBA directly: preserving hidden RGB even when Android may normalize it.
    private fun image(pixel: (Int, Int) -> Int): Pair<ByteArray, ByteArray> {
        val rgba = ByteArray(width * height * 4)
        val raw = ByteArray(height * (1 + width * 4))
        for (y in 0 until height) for (x in 0 until width) {
            val c = pixel(x, y)
            val at = (y * width + x) * 4
            rgba[at] = (c ushr 16).toByte(); rgba[at+1] = (c ushr 8).toByte()
            rgba[at+2] = c.toByte(); rgba[at+3] = (c ushr 24).toByte()
            rgba.copyInto(raw, y * (width * 4 + 1) + 1 + x * 4, at, at + 4)
        }
        val compressed = ByteArrayOutputStream()
        val deflater = Deflater(0)
        try {
            deflater.setInput(raw); deflater.finish()
            val buffer = ByteArray(4096)
            while (!deflater.finished()) {
                val n=deflater.deflate(buffer)
                check(n > 0 || deflater.finished())
                compressed.write(buffer,0,n)
            }
        } finally { deflater.end() }
        val hdr = ByteBuffer.allocate(13).putInt(width).putInt(height)
            .put(8.toByte()).put(6.toByte()).put(0.toByte()).put(0.toByte()).put(0.toByte()).array()
        return (byteArrayOf(137.toByte(),80,78,71,13,10,26,10) +
            chunk("IHDR",hdr)+chunk("IDAT",compressed.toByteArray())+chunk("IEND",ByteArray(0))) to rgba
    }

    private fun pureDigest(png: ByteArray): String = Tuck.optimizePng(png).rgbaSha256!!

    @Test fun opaqueBitmapLosslessCandidateIsExact() {
        val (png, raw) = image { x,y -> 0xff000000.toInt() or (x shl 16) or (y shl 8) or 37 }
        val source = AndroidBitmapCodec.decode(png, width, height, width*height)
        assertNotNull(source)
        assertArrayEquals(raw, source!!.rgba)
        val nativePng = AndroidBitmapCodec.encode(png, width, height, ResourceEncoding.PNG, png.size, false)
        assertNotNull(nativePng)
        assertArrayEquals(raw, AndroidBitmapCodec.decode(nativePng!!,width,height,width*height)!!.rgba)
        if (Build.VERSION.SDK_INT >= 30) {
            val webp = AndroidBitmapCodec.encode(png,width,height,ResourceEncoding.WEBP,png.size,false)
            assertNotNull("WEBP_LOSSLESS encoder must accept ordinary opaque sRGB fixture",webp)
            assertArrayEquals(raw, AndroidBitmapCodec.decode(webp!!,width,height,width*height)!!.rgba)
        } else {
            assertNull(AndroidBitmapCodec.encode(png,width,height,ResourceEncoding.WEBP,png.size,false))
        }
        val choice = AndroidTuck.optimizePng(png,TuckOptions(allowWebp=true))
        assertTrue(choice.bytes.size <= png.size)
        assertArrayEquals(raw,AndroidBitmapCodec.decode(choice.bytes,width,height,width*height)!!.rgba)
        if (Build.VERSION.SDK_INT < 30) assertEquals(ResourceEncoding.PNG,choice.encoding)
        if (choice.encoding == ResourceEncoding.PNG) assertEquals(pureDigest(png),pureDigest(choice.bytes))
    }

    @Test fun fullyTransparentHiddenRgbNeverWebpEvenIfBlack() {
        for (color in listOf(0x00010203,0x00000000)) {
            val (png, _) = image { x,y -> if((x+y)%5==0) color else 0xffabcdef.toInt() }
            val immutable=png.copyOf()
            val choice=AndroidTuck.optimizePng(png,TuckOptions(allowWebp=true))
            assertEquals(ResourceEncoding.PNG,choice.encoding)
            assertEquals(pureDigest(png),pureDigest(choice.bytes))
            assertArrayEquals(immutable,png)
            assertTrue(choice.bytes.size <= png.size)
        }
    }

    @Test fun lowAlphaNeverLosesStraightSamples() {
        val (png, raw) = image { x,y -> ((1+(x+y)%254) shl 24) or ((x+3) shl 16) or (y shl 8) or 17 }
        val choice=AndroidTuck.optimizePng(png,TuckOptions(allowWebp=true))
        assertTrue(choice.bytes.size<=png.size)
        if(choice.encoding==ResourceEncoding.PNG) {
            assertEquals(pureDigest(png),pureDigest(choice.bytes))
        } else {
            assertTrue(Build.VERSION.SDK_INT>=30)
            assertArrayEquals(raw,AndroidBitmapCodec.decode(choice.bytes,width,height,width*height)!!.rgba)
        }
    }

    @Test fun nativeOutputBudgetAndDimensionsAreBounded() {
        val (png, _) = image { x,y -> 0xff000000.toInt() or (x shl 16) or y }
        assertNull(AndroidBitmapCodec.encode(png,width,height,ResourceEncoding.PNG,8,false))
        assertNull(AndroidBitmapCodec.decode(png,width+1,height,width*height))
        assertNull(AndroidBitmapCodec.decode(png,width,height,100))
        assertFalse(AndroidTuck.optimizePng(png,TuckOptions(maxPixels=100)).changed)
        assertFalse(AndroidTuck.optimizePng(byteArrayOf(1,2,3)).changed)
    }

    @Test fun cancellationPropagatesWithoutReturningPartialCandidate() {
        val (png, _) = image { _,_ -> 0xff123456.toInt() }
        var cancelled=false
        try { AndroidTuck.optimizePng(png,TuckOptions(isCancelled={true})) }
        catch (_:CancellationException){ cancelled=true }
        assertTrue(cancelled)
    }
}
