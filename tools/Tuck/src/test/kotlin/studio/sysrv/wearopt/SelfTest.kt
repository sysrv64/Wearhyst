// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearopt

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.CRC32
import java.nio.ByteBuffer
import javax.imageio.ImageIO
import kotlin.random.Random

private fun png(w:Int,h:Int,f:(Int,Int)->Int):ByteArray {
    val im=BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB)
    for(y in 0 until h)for(x in 0 until w)im.setRGB(x,y,f(x,y))
    return ByteArrayOutputStream().also{check(ImageIO.write(im,"png",it))}.toByteArray()
}
private fun chunk(type:String,data:ByteArray):ByteArray {
    val t=type.toByteArray();return ByteBuffer.allocate(data.size+12).putInt(data.size).put(t).put(data)
        .putInt(CRC32().apply{update(t);update(data)}.value.toInt()).array()
}
private fun addAfterHeader(p:ByteArray,type:String,data:ByteArray)=p.copyOfRange(0,33)+chunk(type,data)+p.copyOfRange(33,p.size)
private fun expectFailure(f:()->Unit) {check(runCatching(f).isFailure)}
fun main(){
    ImageIO.setUseCache(false)
    val random=Random(94267)
    val fixtures=listOf(
        "binary" to png(131,103){x,y->if((x+y)%7==0)0xFF123456.toInt()else 0x00ABCDEF},
        "palette" to png(127,89){x,y->listOf(0x00112233,0x80445566.toInt(),0xFF445566.toInt(),0xff00aaff.toInt())[(x/7+y/3)%4]},
        "alpha-gradient" to png(113,91){x,y->((x+y)%256 shl 24) or (x shl 16) or (y shl 8) or 24},
        "gray" to png(101,91){x,y->val v=(x+y)%256;0xff000000.toInt() or (v shl 16) or (v shl 8) or v},
        "random" to png(61,81){_,_->random.nextInt()},
        "odd-width" to png(3,7){x,y->0x10000000 or ((x+y)%3 shl 8)},
        "single" to png(1,1){_,_->0x00010203}
    )
    val temp=Files.createTempDirectory("wearopt-test-")
    try{
        for((label,data)in fixtures){
            val orig=Png.decode(data)
            for(deep in listOf(false,true)){
                val cand=Png.optimize(data,orig,deep)
                check(cand.bytes.size<=data.size)
                check(orig.samePixels(Png.decode(cand.bytes)))
                val accepted=optimizeBytes(data,deep,null,false,temp)
                check(accepted.bytes.size<=data.size)
                check(independentEqual(data,accepted.bytes))
                check(orig.samePixels(Png.decode(accepted.bytes)))
                check(accepted.bytes.contentEquals(optimizeBytes(data,deep,null,false,temp).bytes))
            }
            println("PASS $label balanced/deep + independent roundtrip")
        }
        val a=fixtures.first().second
        val metadata=addAfterHeader(a,"tEXt","Comment\u0000keep exactly".toByteArray())
        val orig=Png.decode(metadata)
        val enc=Png.optimize(metadata,orig,true)
        check(orig.samePixels(Png.decode(enc.bytes)))
        check(Png.decode(enc.bytes).metadata().single().bytes.contentEquals(orig.metadata().single().bytes))
        println("PASS ancillary metadata exact")
        val corrupted=a.copyOf();corrupted[35]=(corrupted[35].toInt() xor 1).toByte()
        expectFailure{Png.decode(corrupted)}
        expectFailure{Png.decode(a.copyOf(a.size-1))}
        expectFailure{Png.decode(a+byteArrayOf(1))}
        val animated=addAfterHeader(a,"acTL",ByteArray(8))
        val skip=optimizeBytes(animated,false,null,false,temp)
        check(skip.method=="original"&&skip.bytes.contentEquals(animated))
        println("PASS CRC/truncation/trailing/APNG refusal")
        val giant=a.copyOfRange(16,29);ByteBuffer.wrap(giant).putInt(200_000).putInt(200_000)
        val fake=a.copyOfRange(0,8)+chunk("IHDR",giant)+a.copyOfRange(33,a.size)
        expectFailure{Png.decode(fake)}
        println("PASS oversized decompression guard")
        val source=temp.resolve("Source")
        val dir=source.resolve("A/res/drawable-nodpi")
        Files.createDirectories(dir)
        Files.writeString(source.resolve("catalog.json"),"{}")
        Files.writeString(source.resolve("A/AndroidManifest.xml"),"<manifest/>")
        Files.write(dir.resolve("img.png"), fixtures[0].second)
        Files.write(dir.resolve("same.png"), fixtures[0].second)
        Files.write(dir.resolve("preview.png"), fixtures[0].second)
        Files.write(dir.resolve("other.9.png"), fixtures[0].second)
        val before=sha(Files.readAllBytes(dir.resolve("img.png")))
        val output=temp.resolve("Output")
        val items=execute(Options(source,output,2,false,"png"))
        check(items.size==2 && items.map{it.outputHash}.distinct().size==1)
        check(Files.exists(output.resolve("A/res/drawable-nodpi/other.9.png")))
        check(Files.readAllBytes(output.resolve("A/res/drawable-nodpi/preview.png")).contentEquals(fixtures[0].second))
        check(sha(Files.readAllBytes(dir.resolve("img.png")))==before)
        check(Files.exists(output.resolve("SHA256SUMS"))&&Files.exists(output.resolve("optimizer-report.json")))
        expectFailure{execute(Options(source,output,2,false,"png"))}
        expectFailure{execute(Options(source,source.resolve("Output"),2,false,"png"))}
        println("PASS copied transaction, duplicate reuse, nine-patch untouched, no overwrite or recursive output")
        val symlink=source.resolve("external")
        try {
            Files.createSymbolicLink(symlink,dir.resolve("img.png"))
            expectFailure{execute(Options(source,temp.resolve("NoPublish"),1,false,"png"))}
            check(!Files.exists(temp.resolve("NoPublish")));Files.delete(symlink)
            println("PASS symlink rejection")
        }catch(e:UnsupportedOperationException){println("SKIP symlinks unsupported")}
        Files.writeString(source.resolve("secret.keystore"),"test")
        expectFailure{execute(Options(source,temp.resolve("NoPublishKey"),1,false,"png"))}
        check(!Files.exists(temp.resolve("NoPublishKey"))); Files.delete(source.resolve("secret.keystore"))
        println("PASS signing material rejection")
        if(System.getenv("WEBP_BIN")!=null){
            val bin=Path.of(System.getenv("WEBP_BIN"))
            val c=Codecs(bin.resolve("cwebp"),bin.resolve("dwebp"))
            val textured=png(150,150){x,y->(((x+y)%256) shl 24) or (x shl 16) or (y shl 8) or 0x70}
            val result=optimizeBytes(textured,false,c,true,temp)
            check(result.bytes.size<=textured.size)
            println("PASS optional codec candidate: ${result.method}")
        }
    } finally{deleteTree(temp)}
    println("All self-tests passed")
}
