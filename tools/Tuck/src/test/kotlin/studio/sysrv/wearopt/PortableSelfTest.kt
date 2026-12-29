// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearopt

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.random.Random

/** Host fixtures intentionally do not depend on ImageIO or android.jar. */
private fun chunk(type: String, data: ByteArray): ByteArray {
    val tag = type.toByteArray(Charsets.US_ASCII)
    return ByteBuffer.allocate(data.size + 12).putInt(data.size).put(tag).put(data)
        .putInt(CRC32().apply { update(tag); update(data) }.value.toInt()).array()
}

private fun fixturePng(width: Int, height: Int, pixel: (Int, Int) -> Int): ByteArray {
    val header = ByteBuffer.allocate(13).putInt(width).putInt(height)
        .put(8.toByte()).put(6.toByte()).put(0.toByte()).put(0.toByte()).put(0.toByte()).array()
    val raw = ByteArray(height * (1 + width * 4))
    for (y in 0 until height) for (x in 0 until width) {
        val c = pixel(x, y)
        val p = y * (width * 4 + 1) + 1 + x * 4
        raw[p] = (c ushr 16).toByte(); raw[p+1] = (c ushr 8).toByte()
        raw[p+2] = c.toByte(); raw[p+3] = (c ushr 24).toByte()
    }
    val z = Deflater(0)
    val data = ByteArrayOutputStream()
    try {
        z.setInput(raw); z.finish(); val buffer = ByteArray(2048)
        while (!z.finished()) {
            val n = z.deflate(buffer)
            check(n > 0 || z.finished())
            data.write(buffer, 0, n)
        }
    } finally { z.end() }
    return byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10) +
        chunk("IHDR", header) + chunk("IDAT", data.toByteArray()) + chunk("IEND", ByteArray(0))
}
private fun addChunk(input: ByteArray, type: String, data: ByteArray): ByteArray =
    input.copyOfRange(0, 33) + chunk(type, data) + input.copyOfRange(33, input.size)
private fun exact(data: ByteArray): RgbaImage = Png.decode(data).let { RgbaImage(it.width, it.height, it.rgba) }
private fun assertUnchangedPixels(source: ByteArray, result: TuckResult) {
    check(result.encoding == ResourceEncoding.PNG)
    check(exact(source).equalTo(exact(result.bytes)))
    check(result.bytes.size <= source.size)
    if (result.changed) check(result.bytes.size < source.size)
}
/** Structurally valid VP8L header only; never passed to production/native decoder.
 * Used with a fake adapter to test the core acceptance contract in isolation. */
private fun webpFraming(width:Int,height:Int,tag:String="VP8L",alpha:Boolean=false):ByteArray {
    val bits=(width-1) or ((height-1) shl 14) or (if(alpha)1 shl 28 else 0)
    return ByteBuffer.allocate(26).order(ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray())
        .putInt(18).put("WEBP".toByteArray()).put(tag.toByteArray()).putInt(5)
        .put(0x2F.toByte()).putInt(bits).put(0.toByte()).array()
}
private class FakeCodec(
    private val source: ByteArray,
    private val normalize: Boolean = false,
    private val mismatchWebp: Boolean = false,
    private val webp: ByteArray = webpFraming(exact(source).width,exact(source).height),
    private val changedPng: ByteArray? = null,
    override val decodesFullyTransparentRgb: Boolean = false,
    override val supportsLosslessWebp: Boolean = true
): PlatformImageCodec {
    var webpEncodeCalls = 0
    var pngEncodeCalls = 0
    private fun rendered(png: ByteArray): RgbaImage = exact(png).let { x ->
        if(normalize) for(i in x.rgba.indices step 4) if((x.rgba[i+3].toInt() and 255) <= 1) {
            x.rgba[i] = 0; x.rgba[i+1] = 0; x.rgba[i+2] = 0
        }
        x
    }
    override fun decode(encoded: ByteArray,width:Int,height:Int,maxPixels:Int):RgbaImage? {
        return if(encoded.contentEquals(webp)) rendered(source).also {
            if(mismatchWebp) it.rgba[0]=(it.rgba[0].toInt() xor 1).toByte()
        } else runCatching { rendered(encoded) }.getOrNull()
    }
    override fun encode(originalPng:ByteArray,width:Int,height:Int,format:ResourceEncoding,maxOutputBytes:Int,deep:Boolean):ByteArray? =
        when(format) {
            ResourceEncoding.PNG -> { pngEncodeCalls++; changedPng }
            ResourceEncoding.WEBP -> { webpEncodeCalls++; webp }
        }
}

fun main() {
    val opaque = fixturePng(113, 81) { x,y -> 0xff000000.toInt() or ((x%13) shl 16) or ((y%17) shl 8) or 24 }
    val hidden = fixturePng(91,63) { x,y -> if ((x+y)%5==0) 0x00ABCDEF else 0xFF123456.toInt() }
    check(Tuck.verifyExactPng(opaque,Tuck.optimizePng(opaque).bytes))
    check(!Tuck.verifyExactPng(opaque,hidden))
    check(!Tuck.verifyExactPng(hidden,fixturePng(91,63) { x,y -> if ((x+y)%5==0) 0x00000000 else 0xFF123456.toInt() }))
    check(!Tuck.verifyExactPng(opaque,addChunk(opaque,"tEXt","changed".toByteArray())))
    val hiddenBlack = fixturePng(71,49) { x,y -> if ((x+y)%4==0) 0x00000000 else 0xFF0A0B0C.toInt() }
    val partial = fixturePng(83,59) { x,y -> ((1+(x+y)%254) shl 24) or (x shl 16) or (y+17) }
    val rng = Random(713)
    val random = fixturePng(53,47) { _,_ -> rng.nextInt() }
    for ((label, data) in listOf("opaque" to opaque, "hidden RGB" to hidden, "hidden black" to hiddenBlack, "low alpha" to partial, "random" to random)) {
        val immutable = data.copyOf()
        for (deep in listOf(false,true)) {
            val result = Tuck.optimizePng(data,TuckOptions(deep=deep))
            assertUnchangedPixels(data,result)
            check(result.rgbaSha256?.length==64)
            check(data.contentEquals(immutable))
        }
        println("PASS portable exact RGBA $label")
    }
    for (data in listOf(hidden,hiddenBlack)) {
        val codec=FakeCodec(data)
        val out=Tuck.optimizePng(data,TuckOptions(allowWebp=true),codec)
        check(codec.webpEncodeCalls==0)
        assertUnchangedPixels(data,out)
    }
    println("PASS hidden-RGB WebP refusal includes transparent black")
    val normalized = FakeCodec(partial,normalize=true)
    val normalResult=Tuck.optimizePng(partial,TuckOptions(allowWebp=true),normalized)
    check(normalized.webpEncodeCalls==0&&normalized.pngEncodeCalls==0)
    assertUnchangedPixels(partial,normalResult)
    val normalizedHidden=FakeCodec(hidden,normalize=true)
    assertUnchangedPixels(hidden,Tuck.optimizePng(hidden,TuckOptions(allowWebp=true),normalizedHidden))
    check(normalizedHidden.webpEncodeCalls==0)
    println("PASS source-native premultiplication mismatch requires pure exact PNG fallback")
    val accepted=FakeCodec(opaque)
    val acceptedResult=Tuck.optimizePng(opaque,TuckOptions(allowWebp=true),accepted)
    check(accepted.webpEncodeCalls==1&&acceptedResult.encoding==ResourceEncoding.WEBP)
    check(acceptedResult.bytes.size<opaque.size)
    val mismatch=FakeCodec(opaque,mismatchWebp=true)
    assertUnchangedPixels(opaque,Tuck.optimizePng(opaque,TuckOptions(allowWebp=true),mismatch))
    check(mismatch.webpEncodeCalls==1)
    val disabled=FakeCodec(opaque,supportsLosslessWebp=false)
    assertUnchangedPixels(opaque,Tuck.optimizePng(opaque,TuckOptions(allowWebp=true),disabled))
    check(disabled.webpEncodeCalls==0)
    assertUnchangedPixels(opaque,Tuck.optimizePng(opaque,TuckOptions(allowWebp=false),FakeCodec(opaque)))
    println("PASS strict native-adapter candidate acceptance, one-pixel mismatch/API disable/opt-in")
    val exactImage=exact(opaque)
    check(Tuck.isStaticLosslessWebp(webpFraming(exactImage.width,exactImage.height),exactImage.width,exactImage.height))
    for(bad in listOf(
        webpFraming(exactImage.width+1,exactImage.height),
        webpFraming(exactImage.width,exactImage.height,"VP8 "),
        webpFraming(exactImage.width,exactImage.height,"ANIM"),
        webpFraming(exactImage.width,exactImage.height)+byteArrayOf(0),
        webpFraming(exactImage.width,exactImage.height).also{it[25]=1}
    )) {
        check(!Tuck.isStaticLosslessWebp(bad,exactImage.width,exactImage.height))
        assertUnchangedPixels(opaque,Tuck.optimizePng(opaque,TuckOptions(allowWebp=true),FakeCodec(opaque,webp=bad)))
    }
    println("PASS WebP framing excludes lossy/animated/wrong size/trailing/nonzero pad")
    val modifiedFixture=fixturePng(113,81) { _,_ -> 0xff00aa00.toInt() }
    val smallerWrong=Png.optimize(modifiedFixture,Png.decode(modifiedFixture),false).bytes
    val nativeWrong=FakeCodec(opaque,changedPng=smallerWrong,supportsLosslessWebp=false)
    assertUnchangedPixels(opaque,Tuck.optimizePng(opaque,TuckOptions(allowWebp=true),nativeWrong))
    check(nativeWrong.pngEncodeCalls==1)
    println("PASS native PNG candidate with changed samples rejected")
    val meta=addChunk(opaque,"tEXt","Comment\u0000must survive".toByteArray())
    val metadataResult=Tuck.optimizePng(meta,TuckOptions(allowWebp=true),FakeCodec(meta))
    assertUnchangedPixels(meta,metadataResult)
    check(Png.decode(meta).metadata().single().bytes.contentEquals(Png.decode(metadataResult.bytes).metadata().single().bytes))
    val apng=addChunk(opaque,"acTL",ByteArray(8))
    val corrupt=opaque.copyOf().also{it[35]=(it[35].toInt() xor 1).toByte()}
    for(data in listOf(apng, corrupt, opaque.copyOf(opaque.size-1), opaque+byteArrayOf(0))) {
        val out=Tuck.optimizePng(data)
        check(!out.changed&&out.bytes===data)
    }
    println("PASS metadata exact, malformed/APNG/truncated/trailing original kept")
    for(opt in listOf(TuckOptions(maxInputBytes=64),TuckOptions(maxPixels=100),TuckOptions(maxDimension=64),TuckOptions(maxWorkingBytes=1024*1024))) {
        check(!Tuck.optimizePng(opaque,opt).changed)
    }
    check(!Tuck.optimizePng(byteArrayOf(1,2,3)).changed)
    var checkpoints=0
    var cancelled=false
    try { Tuck.optimizePng(opaque,TuckOptions(isCancelled={++checkpoints>8})) }
    catch (_:CancellationException) { cancelled=true }
    check(cancelled&&checkpoints>8)
    println("PASS bounds and cooperative cancellation inside processing")
    // A real optional desktop-only reference encoder/decoder verifies the same portable
    // API's actual bitstream check. No WebP executable is required for core or Android.
    val bin=System.getenv("WEBP_BIN")
    if(bin!=null){
        val work=Files.createTempDirectory("tuck-core-webp-")
        try {
            val src=work.resolve("source.png")
            val dest=work.resolve("candidate.webp")
            val dec=work.resolve("decoded.png")
            Files.write(src,opaque)
            val c=ProcessBuilder(Path.of(bin,"cwebp").toString(),"-lossless","-exact","-z","8",src.toString(),"-o",dest.toString())
                .redirectErrorStream(true).start()
            check(c.inputStream.readAllBytes().isNotEmpty()&&c.waitFor()==0)
            val d=ProcessBuilder(Path.of(bin,"dwebp").toString(),dest.toString(),"-o",dec.toString())
                .redirectErrorStream(true).start()
            d.inputStream.readAllBytes();check(d.waitFor()==0)
            check(Tuck.isStaticLosslessWebp(Files.readAllBytes(dest),exactImage.width,exactImage.height))
            check(exact(opaque).equalTo(exact(Files.readAllBytes(dec))))
            val candidateWebp=Files.readAllBytes(dest)
            val decoded=exact(Files.readAllBytes(dec))
            val backend=object:PlatformImageCodec {
                override val supportsLosslessWebp=true
                override fun decode(encoded:ByteArray,width:Int,height:Int,maxPixels:Int):RgbaImage? =
                    if(encoded.contentEquals(candidateWebp))decoded else runCatching{exact(encoded)}.getOrNull()
                override fun encode(originalPng:ByteArray,width:Int,height:Int,format:ResourceEncoding,maxOutputBytes:Int,deep:Boolean):ByteArray? =
                    candidateWebp.takeIf{format==ResourceEncoding.WEBP && it.size<=maxOutputBytes}
            }
            val plain=Tuck.optimizePng(opaque)
            val usingCodec=Tuck.optimizePng(opaque,TuckOptions(allowWebp=true),backend)
            if(candidateWebp.size<plain.bytes.size) {
                check(usingCodec.encoding==ResourceEncoding.WEBP && usingCodec.bytes.contentEquals(candidateWebp))
            } else {
                check(usingCodec.encoding==ResourceEncoding.PNG && usingCodec.bytes.contentEquals(plain.bytes))
            }
            println("PASS actual cwebp lossless container, independent decoded RGBA and end-to-end size selection")
        } finally { Files.walk(work).use{stream->stream.sorted(Comparator.reverseOrder()).forEach(Files::delete)} }
    }
    println("All portable Tuck tests passed")
}
