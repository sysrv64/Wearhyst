// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearopt.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.os.Build
import studio.sysrv.wearopt.PlatformImageCodec
import studio.sysrv.wearopt.ResourceEncoding
import studio.sysrv.wearopt.RgbaImage
import studio.sysrv.wearopt.Tuck
import studio.sysrv.wearopt.TuckOptions
import studio.sysrv.wearopt.TuckResult
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.locks.ReentrantLock

/**
 * On-device resource optimizer. Call on a background worker, not the main thread.
 * The portable exact PNG engine is always available. Android's optional Bitmap
 * encoder is an additional candidate, never trusted without sample verification.
 */
object AndroidTuck {
    private val lock = ReentrantLock()

    /**
     * The input remains untouched; return value may reference the original buffer.
     * [TuckOptions.allowWebp] is opt-in: caller must check same resource name/collisions,
     * preview restrictions and update the output file extension only when WEBP returned.
     *
     * Calls are serialized to avoid multiplying memory peaks. Cooperative cancellation
     * is checked in the core; interrupt waiting workers with runInterruptible or a
     * thread interrupt. Native Bitmap calls are bounded but not interruptible mid-call.
     */
    @JvmStatic
    fun optimizePng(input: ByteArray, options: TuckOptions = TuckOptions()): TuckResult {
        try {
            lock.lockInterruptibly()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw CancellationException("Tuck optimization cancelled while waiting").apply { initCause(e) }
        }
        try {
            if (Thread.currentThread().isInterrupted || options.isCancelled()) {
                throw CancellationException("Tuck optimization cancelled")
            }
            val runtime = Runtime.getRuntime()
            val used = runtime.totalMemory() - runtime.freeMemory()
            // Preserve substantial headroom for the host app and native bitmap heap.
            val budget = minOf(options.maxWorkingBytes, (runtime.maxMemory() - used).coerceAtLeast(0L) / 2)
            if (budget < 1024 * 1024) {
                return TuckResult(input, ResourceEncoding.PNG, "original", null, "insufficient working memory budget")
            }
            return Tuck.optimizePng(input, options.copy(maxWorkingBytes = budget), AndroidBitmapCodec)
        } finally {
            lock.unlock()
        }
    }
}

/** Internal platform adapter: strict unpremultiplied 8-bit sRGB decode, no hidden-RGB promise. */
internal object AndroidBitmapCodec : PlatformImageCodec {
    override val supportsLosslessWebp: Boolean get() = Build.VERSION.SDK_INT >= 30
    // Android/Skia can normalize RGB below alpha=0 even after inPremultiplied=false.
    // Core refuses WebP for ANY fully transparent pixel on this backend.
    override val decodesFullyTransparentRgb: Boolean = false

    private fun open(encoded: ByteArray, width: Int, height: Int, maxPixels: Int): Bitmap? {
        if (encoded.isEmpty() || encoded.size > 32 * 1024 * 1024 ||
            width <= 0 || height <= 0 || width.toLong() * height > maxPixels) return null
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            inScaled = false
        }
        BitmapFactory.decodeByteArray(encoded, 0, encoded.size, bounds)
        if (bounds.outWidth != width || bounds.outHeight != height ||
            bounds.outMimeType !in setOf("image/png", "image/webp")) return null
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPremultiplied = false
            inScaled = false
            inSampleSize = 1
            inMutable = false
            if (Build.VERSION.SDK_INT >= 26) inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        val bitmap = BitmapFactory.decodeByteArray(encoded, 0, encoded.size, options) ?: return null
        if (bitmap.width != width || bitmap.height != height ||
            bitmap.config != Bitmap.Config.ARGB_8888 ||
            (bitmap.hasAlpha() && bitmap.isPremultiplied) ||
            (Build.VERSION.SDK_INT >= 26 && bitmap.colorSpace?.isSrgb != true)) {
            bitmap.recycle()
            return null
        }
        return bitmap
    }

    override fun decode(encoded: ByteArray, width: Int, height: Int, maxPixels: Int): RgbaImage? {
        val bitmap = open(encoded, width, height, maxPixels) ?: return null
        try {
            val output = ByteArray(width * height * 4)
            val row = IntArray(width)
            for (y in 0 until height) {
                if (Thread.currentThread().isInterrupted) throw CancellationException("Tuck decode cancelled")
                bitmap.getPixels(row, 0, width, 0, y, width, 1)
                var at = y * width * 4
                for (argb in row) {
                    output[at++] = (argb ushr 16).toByte()
                    output[at++] = (argb ushr 8).toByte()
                    output[at++] = argb.toByte()
                    output[at++] = (argb ushr 24).toByte()
                }
            }
            return RgbaImage(width, height, output)
        } finally {
            bitmap.recycle()
        }
    }

    override fun encode(
        originalPng: ByteArray, width: Int, height: Int, format: ResourceEncoding,
        maxOutputBytes: Int, deep: Boolean
    ): ByteArray? {
        if (maxOutputBytes <= 0 || maxOutputBytes > 32 * 1024 * 1024) return null
        val compressFormat = when (format) {
            ResourceEncoding.PNG -> Bitmap.CompressFormat.PNG
            ResourceEncoding.WEBP -> {
                if (Build.VERSION.SDK_INT < 30) return null
                Bitmap.CompressFormat.WEBP_LOSSLESS
            }
        }
        val bitmap = open(originalPng, width, height, 4_194_304) ?: return null
        try {
            val out = BoundedOutput(maxOutputBytes)
            // For PNG quality is ignored. For lossless WebP quality controls effort,
            // not visual fidelity; the candidate still must be verified sample-exact.
            val quality = if (format == ResourceEncoding.WEBP && !deep) 75 else 100
            val okay = try {
                bitmap.compress(compressFormat, quality, out)
            } catch (_: IOException) {
                false
            }
            return if (okay && !out.overflow) out.toByteArray() else null
        } finally {
            bitmap.recycle()
        }
    }

    private class BoundedOutput(private val cap: Int) : OutputStream() {
        private val bytes = ByteArrayOutputStream(minOf(32 * 1024, cap))
        var overflow = false
            private set

        private fun reserve(length: Int) {
            if (length > cap - bytes.size()) {
                overflow = true
                throw IOException("Encoded resource exceeds improvement budget")
            }
            if (Thread.currentThread().isInterrupted) throw CancellationException("Tuck encode cancelled")
        }

        override fun write(value: Int) {
            reserve(1)
            bytes.write(value)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            require(offset >= 0 && length >= 0 && offset <= buffer.size - length)
            reserve(length)
            bytes.write(buffer, offset, length)
        }

        fun toByteArray(): ByteArray = bytes.toByteArray()
    }
}
