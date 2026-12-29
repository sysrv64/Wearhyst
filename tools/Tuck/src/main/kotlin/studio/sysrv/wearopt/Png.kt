// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearopt

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.ln

/** Bounded, sample-exact PNG codec. Unsupported features are deliberately left alone. */
internal object Png {
    const val MAX_FILE = 32 * 1024 * 1024
    const val MAX_PIXELS = 4_194_304
    private val signature = byteArrayOf(137.toByte(),80,78,71,13,10,26,10)
    private val supportedAncillary = setOf("PLTE","tRNS","bKGD","pHYs","cHRM","gAMA","sRGB","iCCP","sBIT","tIME","tEXt","zTXt","iTXt")
    data class Chunk(val type: String, val bytes: ByteArray)
    data class Raster(val width: Int, val height: Int, val rgba: ByteArray,
                      val header: ByteArray, val chunks: List<Chunk>, val rows: ByteArray,
                      val filtered: ByteArray, val rowBytes: Int, val bpp: Int) {
        val plain get() = chunks.all { it.type in setOf("IHDR","IDAT","IEND","PLTE","tRNS") }
        fun samePixels(other: Raster) = width == other.width && height == other.height && rgba.contentEquals(other.rgba)
        fun metadata() = chunks.filter { it.type !in setOf("IHDR","IDAT","IEND","PLTE","tRNS") }
    }
    private fun u(b: Byte) = b.toInt() and 255
    private fun i32(b: ByteArray, at: Int) = ByteBuffer.wrap(b,at,4).int
    private fun channels(type: Int) = when(type) { 0,3 -> 1; 2 -> 3; 4 -> 2; 6 -> 4; else -> error("Unsupported color type") }
    private fun validDepth(type: Int, depth: Int) = when(type) { 0,3 -> depth in setOf(1,2,4,8); 2,4,6 -> depth == 8; else -> false }
    /** Cheap bounded preflight before allocating/inflating. Full decode verifies CRC/framing. */
    fun dimensions(input: ByteArray): Pair<Int,Int>? {
        if (input.size !in 45..MAX_FILE || !input.copyOfRange(0,8).contentEquals(signature) ||
            i32(input,8)!=13 || !input.copyOfRange(12,16).contentEquals("IHDR".toByteArray(Charsets.US_ASCII))) return null
        val w=i32(input,16); val h=i32(input,20)
        return if(w>0 && h>0 && w.toLong()*h<=MAX_PIXELS) w to h else null
    }
    private fun chunks(input: ByteArray, checkpoint: ()->Unit): List<Chunk> {
        require(input.size in 45..MAX_FILE && input.copyOfRange(0,8).contentEquals(signature)) {"Invalid PNG signature/size"}
        val result = ArrayList<Chunk>()
        var at = 8; var ended = false; var idat = false; var afterIdat = false
        while (at < input.size) {
            checkpoint(); require(!ended && input.size - at >= 12 && result.size < 8192) {"Invalid PNG framing"}
            val n = i32(input,at); require(n >= 0 && n <= input.size - at - 12) {"Invalid PNG chunk size"}
            val type = String(input,at+4,4,Charsets.US_ASCII)
            require(type.length == 4 && type.all { it in 'A'..'Z' || it in 'a'..'z' })
            val crc = CRC32().apply { update(input,at+4,4+n) }.value.toInt()
            require(crc == i32(input,at+8+n)) {"Bad PNG CRC"}
            require(result.isNotEmpty() || type == "IHDR")
            when(type) {
                "IHDR" -> require(result.isEmpty() && n == 13)
                "IDAT" -> {require(!afterIdat); idat = true}
                "IEND" -> {require(idat && n == 0); ended = true}
                else -> {require(type in supportedAncillary) {"Unsupported PNG chunk $type"}; if (idat) afterIdat = true}
            }
            result.add(Chunk(type,input.copyOfRange(at+8,at+8+n))); at += n+12
        }
        require(ended && at == input.size)
        return result
    }
    private fun inflate(input: ByteArray, size: Int, checkpoint: ()->Unit): ByteArray {
        val z = Inflater()
        try {
            z.setInput(input)
            val out = ByteArray(size)
            var at = 0
            while (!z.finished() && at < size) {
                checkpoint(); val n = z.inflate(out,at,size-at)
                require(n > 0 || z.finished()) {"Truncated or stalled IDAT"}; at += n
            }
            // Enforce exact output and complete zlib stream (including checksum).
            if (!z.finished()) require(z.inflate(ByteArray(1)) == 0 && z.finished())
            require(at == size && z.remaining == 0) {"Unexpected IDAT length"}
            return out
        } finally {z.end()}
    }
    private fun paeth(a:Int,b:Int,c:Int): Int {
        val p=a+b-c; val pa=abs(p-a); val pb=abs(p-b); val pc=abs(p-c)
        return if(pa<=pb && pa<=pc) a else if(pb<=pc) b else c
    }
    private fun predictor(kind:Int, a:Int,b:Int,c:Int) = when(kind) {0->0;1->a;2->b;3->(a+b)/2;4->paeth(a,b,c);else->error("Bad PNG filter")}
    fun decode(bytes: ByteArray, checkpoint: ()->Unit = {}): Raster {
        checkpoint(); val chunks=chunks(bytes,checkpoint); val hdr=chunks.first().bytes
        val w=i32(hdr,0); val h=i32(hdr,4); val depth=u(hdr[8]); val type=u(hdr[9])
        require(w>0 && h>0 && w.toLong()*h<=MAX_PIXELS) {"Unsupported PNG dimensions"}
        require(validDepth(type,depth) && hdr[10]==0.toByte() && hdr[11]==0.toByte() && hdr[12]==0.toByte()) {"Unsupported bit depth/interlace"}
        val ch=channels(type); val stride=(w*ch*depth+7)/8; val bpp=maxOf(1,(ch*depth+7)/8)
        val idat=ByteArrayOutputStream().apply { chunks.filter{it.type=="IDAT"}.forEach{write(it.bytes)} }.toByteArray()
        val filtered=inflate(idat,h*(stride+1),checkpoint); val rows=ByteArray(h*stride)
        for(y in 0 until h) {
            if(y%16==0)checkpoint(); val kind=u(filtered[y*(stride+1)]); require(kind in 0..4)
            val row=y*stride
            for(x in 0 until stride) {
                val a=if(x>=bpp)u(rows[row+x-bpp]) else 0
                val b=if(y>0)u(rows[row+x-stride]) else 0
                val c=if(y>0&&x>=bpp)u(rows[row+x-stride-bpp]) else 0
                rows[row+x]=(u(filtered[y*(stride+1)+1+x])+predictor(kind,a,b,c)).toByte()
            }
        }
        val palette=chunks.singleOrNull{it.type=="PLTE"}?.bytes
        val trns=chunks.singleOrNull{it.type=="tRNS"}?.bytes
        require(chunks.count{it.type=="PLTE"}<=1 && chunks.count{it.type=="tRNS"}<=1)
        if(type==3) {require(palette!=null && palette.size in 3..768 && palette.size%3==0 && palette.size/3<=1.shl(depth)); require(trns==null||trns.size<=palette.size/3)}
        if(type==0) require(trns==null||trns.size==2)
        if(type==2) require(trns==null||trns.size==6)
        if(type==4||type==6) require(trns==null)
        fun t16(n:Int) = (u(trns!![n]) shl 8) or u(trns[n+1])
        val rgba=ByteArray(w*h*4)
        val max=(1 shl depth)-1
        for(y in 0 until h) for(x in 0 until w) {
            if(x==0 && y%16==0)checkpoint(); val o=(y*w+x)*4; val r=y*stride
            val s=if(depth==8) u(rows[r+x*ch]) else (u(rows[r+(x*depth/8)]) shr (8-depth-x*depth%8)) and max
            fun sample(k:Int)=u(rows[r+x*ch+k])
            when(type) {
                0 -> {val v=(s*255/max).toByte();rgba[o]=v;rgba[o+1]=v;rgba[o+2]=v;rgba[o+3]=(if(trns!=null&&s==t16(0))0 else 255).toByte()}
                2 -> {rgba[o]=rows[r+3*x];rgba[o+1]=rows[r+3*x+1];rgba[o+2]=rows[r+3*x+2];rgba[o+3]=(if(trns!=null&&s==t16(0)&&sample(1)==t16(2)&&sample(2)==t16(4))0 else 255).toByte()}
                3 -> {require(s<palette!!.size/3);for(k in 0..2)rgba[o+k]=palette[s*3+k];rgba[o+3]=trns?.getOrNull(s)?:255.toByte()}
                4 -> {rgba[o]=s.toByte();rgba[o+1]=s.toByte();rgba[o+2]=s.toByte();rgba[o+3]=sample(1).toByte()}
                6 -> {for(k in 0..3) rgba[o+k]=rows[r+4*x+k]}
            }
        }
        return Raster(w,h,rgba,hdr,chunks,rows,filtered,stride,bpp)
    }
    private enum class Filter { SAD, ENTROPY, NONE, PAETH }
    private fun filter(raw:ByteArray, stride:Int, bpp:Int, h:Int, mode:Filter, checkpoint:()->Unit):ByteArray {
        val out=ByteArray(h*(stride+1));val options=Array(5){ByteArray(stride)}
        val hist=IntArray(256)
        val xlog=if(mode==Filter.ENTROPY) DoubleArray(stride+1){ if(it==0)0.0 else it*ln(it.toDouble()) } else DoubleArray(0)
        for(y in 0 until h) {
            if(y%16==0)checkpoint(); val row=y*stride;var best=Double.POSITIVE_INFINITY;var chosen=0
            val candidates=when(mode){Filter.NONE->0..0;Filter.PAETH->4..4;else->0..4}
            for(k in candidates) {
                var score=0.0; if(mode==Filter.ENTROPY)hist.fill(0)
                val dest=options[k]
                for(x in 0 until stride) {
                    val a=if(x>=bpp)u(raw[row+x-bpp]) else 0;val b=if(y>0)u(raw[row+x-stride]) else 0
                    val c=if(y>0&&x>=bpp)u(raw[row+x-stride-bpp]) else 0
                    val bval=(u(raw[row+x])-predictor(k,a,b,c)).toByte()
                    dest[x]=bval
                    if(mode==Filter.ENTROPY)hist[u(bval)]++ else score+=abs(bval.toInt())
                }
                if(mode==Filter.ENTROPY) for(n in hist)score-=xlog[n]
                if(score<best){best=score;chosen=k}
            }
            val o=y*(stride+1);out[o]=chosen.toByte();options[chosen].copyInto(out,o+1)
        }
        return out
    }
    private fun compress(bytes:ByteArray, strategy:Int, checkpoint:()->Unit):ByteArray {
        val z=Deflater(9); try {
            z.setStrategy(strategy);z.setInput(bytes);z.finish()
            val out=ByteArrayOutputStream();val buf=ByteArray(32768)
            var stalls=0;while(!z.finished()){ checkpoint(); val n=z.deflate(buf); if(n>0){out.write(buf,0,n);stalls=0}else require(++stalls<32){"Stalled deflater"} }
            return out.toByteArray()
        }finally{z.end()}
    }
    private fun pack(chunks:List<Chunk>):ByteArray {
        val out=ByteArrayOutputStream();val d=DataOutputStream(out);d.write(signature)
        for(c in chunks){val type=c.type.toByteArray(Charsets.US_ASCII);d.writeInt(c.bytes.size);d.write(type);d.write(c.bytes)
            d.writeInt(CRC32().apply{ update(type);update(c.bytes) }.value.toInt())}
        return out.toByteArray()
    }
    private fun replaceIdat(chunks:List<Chunk>, data:ByteArray):ByteArray {
        var done=false;val out=ArrayList<Chunk>()
        for(c in chunks) if(c.type!="IDAT")out.add(c) else if(!done){out.add(Chunk("IDAT",data));done=true}
        return pack(out)
    }
    data class Encoding(val bytes:ByteArray,val method:String)
    /** Selection is by actual compressed byte count, never entropy alone. */
    fun optimize(input:ByteArray, raster:Raster, deep:Boolean=false, checkpoint:()->Unit={}):Encoding {
        checkpoint()
        var best=Encoding(input,"original")
        val modes=if(deep)listOf(Filter.SAD,Filter.ENTROPY,Filter.NONE,Filter.PAETH)else listOf(Filter.SAD,Filter.ENTROPY)
        fun consider(raw:ByteArray,stride:Int,bpp:Int, template:List<Chunk>, name:String, original:ByteArray?=null){
            fun tryFiltered(f:ByteArray,label:String) {
                for(s in if(deep) listOf(Deflater.DEFAULT_STRATEGY,Deflater.FILTERED) else listOf(Deflater.DEFAULT_STRATEGY)){
                    checkpoint(); val bytes=replaceIdat(template,compress(f,s,checkpoint))
                    if(bytes.size<best.bytes.size)best=Encoding(bytes,"$name/$label")
                }
            }
            if(original!=null)tryFiltered(original,"original-filter")
            for(m in modes)tryFiltered(filter(raw,stride,bpp,raster.height,m,checkpoint),m.name.lowercase())
        }
        consider(raster.rows,raster.rowBytes,raster.bpp,raster.chunks,"png",raster.filtered)
        if(raster.plain){
            val w=raster.width; val h=raster.height;val rgba=raster.rgba
            fun candidate(type:Int,depth:Int,raw:ByteArray,stride:Int,pal:ByteArray?=null,trans:ByteArray?=null,name:String) {
                val header=raster.header.copyOf();header[8]=depth.toByte();header[9]=type.toByte()
                val template=buildList{add(Chunk("IHDR",header));if(pal!=null)add(Chunk("PLTE",pal));if(trans!=null)add(Chunk("tRNS",trans));add(Chunk("IDAT",byteArrayOf()));add(Chunk("IEND",byteArrayOf()))}
                consider(raw,stride,maxOf(1,(channels(type)*depth+7)/8),template,name)
            }
            var opaque=true;var gray=true;val colors=LinkedHashMap<Int,Int>()
            for(o in rgba.indices step 4){
                if(o%16384==0)checkpoint(); if(u(rgba[o+3])!=255)opaque=false
                if(rgba[o]!=rgba[o+1]||rgba[o]!=rgba[o+2])gray=false
                if(colors.size<=256){
                    val c=(u(rgba[o]) shl 24) or (u(rgba[o+1]) shl 16) or (u(rgba[o+2]) shl 8) or u(rgba[o+3])
                    colors[c]=(colors[c]?:0)+1
                }
            }
            if(opaque && u(raster.header[9])!=2 && !gray){
                val raw=ByteArray(w*h*3);for(i in 0 until w*h)rgba.copyInto(raw,3*i,4*i,4*i+3)
                candidate(2,8,raw,w*3,name="rgb")
            }
            if(gray){
                val ch=if(opaque)1 else 2;val raw=ByteArray(w*h*ch)
                for(i in 0 until w*h){raw[ch*i]=rgba[4*i];if(ch==2)raw[ch*i+1]=rgba[4*i+3]}
                candidate(if(opaque)0 else 4,8,raw,w*ch,name="grayscale")
            }
            if(colors.size<=256){
                val depth=when(colors.size){in 1..2->1;in 3..4->2;in 5..16->4;else->8}
                val stride=(w*depth+7)/8
                val variants=if(deep)listOf(colors.keys.toList(), colors.entries.sortedWith(compareByDescending<Map.Entry<Int,Int>>{it.value}.thenBy{it.key}).map{it.key})else listOf(colors.keys.toList())
                for(palette in variants){
                    val pal=ByteArray(palette.size*3);val a=ByteArray(palette.size);val map=HashMap<Int,Int>()
                    for((i,c)in palette.withIndex()){map[c]=i;pal[i*3]=(c ushr 24).toByte();pal[i*3+1]=(c ushr 16).toByte();pal[i*3+2]=(c ushr 8).toByte();a[i]=c.toByte()}
                    val raw=ByteArray(stride*h)
                    for(y in 0 until h)for(x in 0 until w){if(x==0&&y%16==0)checkpoint();val o=(y*w+x)*4;val c=(u(rgba[o]) shl 24) or (u(rgba[o+1]) shl 16) or (u(rgba[o+2]) shl 8) or u(rgba[o+3]);val at=y*stride+x*depth/8;raw[at]=(u(raw[at]) or (map.getValue(c) shl (8-depth-x*depth%8))).toByte()}
                    val last=a.indexOfLast{u(it)!=255}
                    candidate(3,depth,raw,stride,pal,if(last<0)null else a.copyOf(last+1),"exact-palette")
                }
            }
        }
        if(best.bytes!==input){
            val check=decode(best.bytes,checkpoint)
            require(raster.samePixels(check)) {"Pixel equality failure"}
            val sameMeta=raster.metadata().zip(check.metadata()).all{(a,b)->a.type==b.type&&a.bytes.contentEquals(b.bytes)} && raster.metadata().size==check.metadata().size
            require(sameMeta){"Metadata equality failure"}
        }
        return best
    }
}
