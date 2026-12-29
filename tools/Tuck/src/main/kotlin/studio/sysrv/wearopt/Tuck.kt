// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearopt

import java.security.MessageDigest
import java.util.concurrent.CancellationException

/** Resource extension returned to a caller. The caller is responsible for name/collision policy. */
enum class ResourceEncoding(val extension: String) { PNG("png"), WEBP("webp") }

/**
 * Limits for one byte-array optimization. Defaults are deliberately phone-friendly.
 * More than one worker multiplies the working memory; AndroidTuck serializes calls.
 */
data class TuckOptions(
    val allowWebp: Boolean = false,
    val deep: Boolean = false,
    val maxInputBytes: Int = 8 * 1024 * 1024,
    val maxPixels: Int = 1_048_576,
    val maxDimension: Int = 4096,
    val maxWorkingBytes: Long = 128L * 1024 * 1024,
    val isCancelled: () -> Boolean = { false }
) {
    init {
        require(maxInputBytes in 45..Png.MAX_FILE)
        require(maxPixels in 1..Png.MAX_PIXELS)
        require(maxDimension in 1..16_384)
        require(maxWorkingBytes in 1024L * 1024..512L * 1024 * 1024)
    }
}

/** Candidate byte buffer owned by the caller. Original input is never mutated. */
data class TuckResult(
    val bytes: ByteArray,
    val encoding: ResourceEncoding,
    val method: String,
    val rgbaSha256: String?,
    val reason: String? = null
) {
    val changed: Boolean get() = method != "original"
}

/** Decoded straight (unpremultiplied) 8-bit RGBA in row-major order. */
data class RgbaImage(val width: Int, val height: Int, val rgba: ByteArray) {
    init {
        require(width > 0 && height > 0 && width.toLong() * height <= Int.MAX_VALUE / 4 &&
            width.toLong() * height * 4 == rgba.size.toLong())
    }
    internal fun equalTo(other: RgbaImage): Boolean =
        width == other.width && height == other.height && rgba.contentEquals(other.rgba)
}

/**
 * Trusted optional platform adapter. No native encoder/decoder is necessary for exact PNG.
 * The portable core, rather than the adapter, decides whether a candidate is accepted.
 * decode must return straight sRGB RGBA (never just premultiplied/native pixel comparison),
 * or null on incompatible config, dimensions, corruption, or unsupported encoding.
 *
 * Most Android WebP decoders cannot prove the RGB samples beneath alpha 0. Such adapters
 * MUST leave [decodesFullyTransparentRgb] false; WebP will then be rejected for every
 * input containing a fully transparent pixel (including transparent black).
 */
interface PlatformImageCodec {
    val supportsLosslessWebp: Boolean
    val decodesFullyTransparentRgb: Boolean get() = false

    fun decode(encoded: ByteArray, width: Int, height: Int, maxPixels: Int): RgbaImage?

    /** Encode from the original bounded PNG; return null on unsupported/larger output. */
    fun encode(
        originalPng: ByteArray, width: Int, height: Int,
        format: ResourceEncoding, maxOutputBytes: Int, deep: Boolean
    ): ByteArray?
}

/**
 * Portable, lossless resource optimizer for desktop JVM and Android. Byte-oriented, no
 * java.awt, javax.imageio, subprocesses, filesystem, networking, SDK or signing dependency.
 *
 * A changed PNG is checked with the bounded independent sample decoder, including RGB
 * under alpha=0 and non-pixel metadata. If a platform adapter is supplied, it also checks
 * platform-decoded equality. WebP additionally requires exact raw sample equality and
 * strictly lossless, static metadata-free RIFF framing.
 */
object Tuck {
    @JvmStatic
    fun optimizePng(
        input: ByteArray,
        options: TuckOptions = TuckOptions(),
        codec: PlatformImageCodec? = null
    ): TuckResult {
        fun checkpoint() {
            if (Thread.currentThread().isInterrupted || options.isCancelled()) {
                throw CancellationException("Tuck optimization cancelled")
            }
        }
        val original = TuckResult(input, ResourceEncoding.PNG, "original", null)
        fun skip(reason: String) = original.copy(reason = reason)
        checkpoint()
        if (input.size !in 45..options.maxInputBytes) return skip("input exceeds size limit or is not PNG")
        // Check dimensions and estimate peak live+transient memory BEFORE full inflation.
        val dimensions = Png.dimensions(input) ?: return skip("invalid PNG header or dimensions")
        val (width, height) = dimensions
        val pixels = width.toLong() * height
        if (pixels > options.maxPixels || width > options.maxDimension || height > options.maxDimension)
            return skip("input exceeds pixel or dimension limit")
        val workingEstimate = 80L * pixels + 10L * input.size + 4L * 1024 * 1024
        if (workingEstimate > options.maxWorkingBytes) return skip("working memory estimate exceeds budget")
        val image = try {
            Png.decode(input, ::checkpoint)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return skip("unsupported or invalid PNG: " + (e.message ?: e.javaClass.simpleName))
        }
        checkpoint()
        val digest = sha256(image.rgba)
        var result = original.copy(rgbaSha256 = digest)
        // Preserve compressed profile/text metadata and unknown/large chunks fail-closed.
        if (image.chunks.any { it.type in setOf("iCCP", "zTXt", "iTXt") ||
                    it.type !in setOf("IDAT", "IHDR", "IEND") && it.bytes.size > 1_048_576 }) {
            return result.copy(reason = "compressed or large ancillary metadata kept untouched")
        }
        val exact = RgbaImage(image.width, image.height, image.rgba)
        fun decodePlatform(data: ByteArray): RgbaImage? {
            checkpoint()
            return try {
                codec?.decode(data, width, height, options.maxPixels)
                    ?.takeIf { it.width == width && it.height == height }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        }
        val platformOriginal = decodePlatform(input)
        if (codec != null && platformOriginal == null) {
            return result.copy(reason = "platform cannot independently decode original PNG")
        }
        fun pngCandidate(data: ByteArray, method: String) {
            checkpoint()
            if (data.size !in 45 until result.bytes.size) return
            val candidate = try { Png.decode(data, ::checkpoint) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { return }
            if (!image.samePixels(candidate) || !sameMetadata(image, candidate)) return
            if (codec != null && !platformOriginal!!.equalTo(decodePlatform(data) ?: return)) return
            result = TuckResult(data, ResourceEncoding.PNG, method, digest)
        }
        try {
            val png = Png.optimize(input, image, options.deep, ::checkpoint)
            pngCandidate(png.bytes, png.method)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            result = result.copy(reason = "PNG candidate not accepted: " + (e.message ?: e.javaClass.simpleName))
        }
        // Native encoder gets only profile-free static sources whose independent raw
        // decode agrees with the pure PNG decoder. In particular, any premultiplication
        // or color conversion mismatch prohibits native recompression.
        if (codec != null && image.plain && exact.equalTo(platformOriginal!!)) {
            fun nativeEncode(format: ResourceEncoding): ByteArray? {
                checkpoint()
                if (result.bytes.size < 2) return null
                return try {
                    codec.encode(input, width, height, format, result.bytes.size - 1, options.deep)
                        ?.takeIf { it.isNotEmpty() && it.size < result.bytes.size }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            }
            nativeEncode(ResourceEncoding.PNG)?.let { pngCandidate(it, "platform-png-exact") }
            val zeroAlpha = image.rgba.indices.step(4).any { image.rgba[it + 3].toInt() == 0 }
            if (options.allowWebp && codec.supportsLosslessWebp &&
                (codec.decodesFullyTransparentRgb || !zeroAlpha)) {
                val webp = nativeEncode(ResourceEncoding.WEBP)
                if (webp != null && isStaticLosslessWebp(webp, width, height)) {
                    val decoded = decodePlatform(webp)
                    if (decoded != null && exact.equalTo(decoded)) {
                        result = TuckResult(webp, ResourceEncoding.WEBP, "platform-webp-lossless-exact", digest)
                    }
                }
            }
        }
        checkpoint()
        return if (result.changed) result
        else result.copy(reason = result.reason ?: "no smaller verified lossless candidate")
    }

    /** Recheck an untrusted optimization receipt without trusting its reported pixel hash.
     * Changed encodings are accepted only after bounded decoding and exact straight RGBA
     * comparison, including hidden RGB and ancillary metadata. */
    @JvmStatic
    fun verifyExactPng(original: ByteArray, candidate: ByteArray): Boolean {
        if (original.contentEquals(candidate)) return true
        if (original.size !in 45..Png.MAX_FILE || candidate.size !in 45..Png.MAX_FILE) return false
        return try {
            val a = Png.dimensions(original) ?: return false
            val b = Png.dimensions(candidate) ?: return false
            if (a != b || a.first.toLong()*a.second > 1_048_576L ||
                80L*a.first*a.second + 10L*(original.size+candidate.size) > 128L*1024*1024) return false
            val x = Png.decode(original)
            val y = Png.decode(candidate)
            x.samePixels(y) && sameMetadata(x,y)
        } catch (_: Exception) { false }
    }

    private fun sameMetadata(a: Png.Raster, b: Png.Raster): Boolean {
        val x = a.metadata()
        val y = b.metadata()
        return x.size == y.size && x.zip(y).all { (one, two) ->
            one.type == two.type && one.bytes.contentEquals(two.bytes)
        }
    }

    private fun sha256(data: ByteArray): String {
        val h = MessageDigest.getInstance("SHA-256").digest(data)
        val digits = "0123456789abcdef"
        return buildString(h.size * 2) {
            for (b in h) {
                val v = b.toInt() and 255
                append(digits[v ushr 4]); append(digits[v and 15])
            }
        }
    }

    /** Reject lossy VP8, ANIM/ANMF, profiling/metadata, wrong dims, framing and trailing bytes. */
    internal fun isStaticLosslessWebp(bytes: ByteArray, width: Int, height: Int): Boolean {
        fun tag(at: Int, text: String): Boolean =
            at >= 0 && at + text.length <= bytes.size && text.indices.all { bytes[at + it].toInt() == text[it].code }
        fun u(at: Int) = bytes[at].toLong() and 255
        fun u32(at: Int) = u(at) or (u(at + 1) shl 8) or (u(at + 2) shl 16) or (u(at + 3) shl 24)
        fun u24(at: Int) = u(at) or (u(at + 1) shl 8) or (u(at + 2) shl 16)
        if (bytes.size < 26 || !tag(0, "RIFF") || !tag(8, "WEBP") || u32(4) != bytes.size - 8L) return false
        var at = 12
        var extended = false
        var lossless = false
        while (at < bytes.size) {
            if (bytes.size - at < 8 || lossless) return false
            val size = u32(at + 4)
            val body = at + 8
            if (size > bytes.size - body) return false
            val next = body.toLong() + size + size % 2
            if (next > bytes.size || (size % 2 == 1L && bytes[(next - 1).toInt()] != 0.toByte())) return false
            when {
                tag(at, "VP8X") && !extended && at == 12 -> {
                    if (size != 10L || u(body) and 0xEF != 0L ||
                        u24(body + 1) != 0L ||
                        u24(body + 4) + 1L != width.toLong() ||
                        u24(body + 7) + 1L != height.toLong()) return false
                    extended = true
                }
                tag(at, "VP8L") -> {
                    if (size < 5 || u(body) != 0x2FL) return false
                    val header = u32(body + 1)
                    if ((header and 0x3FFF) + 1L != width.toLong() ||
                        ((header shr 14) and 0x3FFF) + 1L != height.toLong() ||
                        header shr 29 != 0L) return false
                    lossless = true
                }
                else -> return false
            }
            at = next.toInt()
        }
        return at == bytes.size && lossless
    }
}
