// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearos.catalogue

import studio.sysrv.fastwwf.pack.RawFace
import studio.sysrv.fastwwf.pack.ResourceBlob
import java.util.Collections
import java.util.Base64
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

private val SAFE_PATH = Regex("[A-Za-z0-9._/-]+")
private val RES_DIR = Regex("(?:raw|xml|font|drawable(?:-nodpi)?|values(?:-[A-Za-z0-9-]+)?)")
private val RES_FILE = Regex("[a-z0-9_]+\\.(?:xml|txt|png|webp|jpg|jpeg|ttf|otf)")
const val FASTWWF_PROFILE_ASSET = "assets/fastwwf-profile.tsv"
private const val MAX_PROFILE = 4 * 1024 * 1024
private val REQUIRED = setOf("AndroidManifest.xml","res/raw/watchface.xml","res/xml/watch_face_info.xml",
    "res/drawable-nodpi/preview.png","assets/licenses/GPL-3.0.txt","assets/licenses/WATCH-FACES-NOTICE.txt")

private fun validRawPath(path: String) {
    val parts = path.split('/')
    if (path.length > 240 || !SAFE_PATH.matches(path) || parts.any { it.isEmpty() || it == "." || it == ".." })
        invalid("Unsafe bundle path")
    if (path == "AndroidManifest.xml" || path == "assets/NOTICE.txt" || path == FASTWWF_PROFILE_ASSET) return
    if (parts.first() == "res") {
        if (parts.size != 3 || !RES_DIR.matches(parts[1]) || !RES_FILE.matches(parts[2])) invalid("Invalid resource path")
        val ext = parts[2].substringAfterLast('.')
        val allowed = when {
            parts[1] == "raw" -> setOf("xml", "txt")
            parts[1] == "xml" || parts[1].startsWith("values") -> setOf("xml")
            parts[1] == "font" -> setOf("ttf", "otf")
            else -> setOf("png", "webp", "jpg", "jpeg", "xml")
        }
        if (ext !in allowed) invalid("Invalid resource type")
        return
    }
    if (parts.size >= 3 && parts[0] == "assets" && parts[1] == "licenses" &&
        parts.last().substringAfterLast('.').lowercase(Locale.ROOT) in setOf("txt","md","license","lic")) return
    invalid("Unexpected raw bundle path")
}

private class ZipBytes(val bytes: ByteArray) {
    fun range(offset: Int, length: Int) {
        if (offset < 0 || length < 0 || offset.toLong()+length > bytes.size) invalid("Truncated ZIP")
    }
    fun u16(o: Int): Int {
        range(o,2)
        return (bytes[o].toInt() and 255) or ((bytes[o+1].toInt() and 255) shl 8)
    }
    fun u32(o: Int): Long {
        range(o,4)
        return (bytes[o].toLong() and 255) or ((bytes[o+1].toLong() and 255) shl 8) or
            ((bytes[o+2].toLong() and 255) shl 16) or ((bytes[o+3].toLong() and 255) shl 24)
    }
    fun boundedInt(o: Int, max: Long): Int {
        val n=u32(o)
        if (n > max || n > Int.MAX_VALUE) invalid("ZIP size or offset out of bounds")
        return n.toInt()
    }
    fun ascii(o: Int, len: Int): String {
        range(o,len)
        if (len !in 1..240 || (o until o+len).any { (bytes[it].toInt() and 255) > 127 }) invalid("Non-ASCII or oversized ZIP entry name")
        return String(bytes,o,len,Charsets.US_ASCII)
    }
}
private data class CentralEntry(
    val path: String, val crc: Long, val method: Int, val flags: Int, val version: Int,
    val packed: Int, val unpacked: Int, val local: Int, val time: Int, val date: Int
)

/** Strict publisher ZIP profile. Verify both central and local headers,
 * omit any file-system extraction, reject links/ZIP64/executable paths,
 * and inflate only within pre-validated size limits. */
internal object RawBundle {
    fun read(bytes: ByteArray, entry: CatalogueEntry, limits: CatalogueLimits): RawFace {
        if (bytes.size.toLong()!=entry.bundle.byteCount || bytes.size>limits.maxBundleBytes || bytes.size<22)
            invalid("ZIP size mismatch")
        val z=ZipBytes(bytes)
        val end=bytes.size-22
        if (z.u32(end)!=0x06054b50L || z.u16(end+4)!=0 || z.u16(end+6)!=0 || z.u16(end+20)!=0)
            invalid("ZIP must be single-disk, non-ZIP64, no trailing data or comment")
        val count=z.u16(end+10)
        if (count != z.u16(end+8) || count!=entry.bundle.entryCount || count !in 1..limits.maxEntries || count==65535)
            invalid("ZIP entry count mismatch")
        val cSize=z.boundedInt(end+12,end.toLong())
        val cOff=z.boundedInt(end+16,end.toLong())
        if (cOff.toLong()+cSize!=end.toLong() || cSize<count.toLong()*46L) invalid("Invalid central directory bounds")
        var cp=cOff
        var total=0L
        var prior=""
        val central=ArrayList<CentralEntry>(count)
        val folded=HashSet<String>(count)
        repeat(count) {
            z.range(cp,46)
            if(cp.toLong()+46>end || z.u32(cp)!=0x02014b50L) invalid("Invalid central ZIP header")
            val madeBy=z.u16(cp+4); val version=z.u16(cp+6); val flags=z.u16(cp+8); val method=z.u16(cp+10)
            val tm=z.u16(cp+12); val date=z.u16(cp+14); val crc=z.u32(cp+16)
            val packed=z.boundedInt(cp+20,limits.maxBundleBytes.toLong())
            val unpacked=z.boundedInt(cp+24,limits.maxEntryBytes.toLong())
            val nameLen=z.u16(cp+28); val extra=z.u16(cp+30); val comment=z.u16(cp+32)
            val disk=z.u16(cp+34); val internal=z.u16(cp+36); val external=z.u32(cp+38)
            val local=z.boundedInt(cp+42,cOff.toLong())
            // Python canonical producer: regular Unix 0644 file, ASCII names;
            // no encryption, data descriptor, extra records, directory, or symlink.
            if(madeBy != (3 shl 8 or 20) || version!=20 || flags !in setOf(0,0x800) ||
                method !in setOf(0,8) || tm!=0 || date!=33 || extra!=0 || comment!=0 || disk!=0 || internal!=0 ||
                external!=0x81a40000L) invalid("Unsupported ZIP profile (including links or metadata)")
            if (cp.toLong()+46+nameLen>end) invalid("Truncated central filename")
            val name=z.ascii(cp+46,nameLen)
            validRawPath(name)
            if (name==FASTWWF_PROFILE_ASSET && unpacked>MAX_PROFILE) invalid("Compatibility profile size limit")
            if (name<=prior || !folded.add(name.lowercase(Locale.ROOT))) invalid("Duplicate, case-colliding or unordered ZIP path")
            prior=name
            if (method==0 && packed!=unpacked) invalid("Stored ZIP size mismatch")
            total+=unpacked
            if(total>limits.maxUncompressedBytes || total>entry.bundle.uncompressedBytes) invalid("Aggregate inflated size limit")
            central.add(CentralEntry(name,crc,method,flags,version,packed,unpacked,local,tm,date))
            cp+=46+nameLen
        }
        if(cp!=end || total!=entry.bundle.uncompressedBytes) invalid("Central directory or inflated size mismatch")
        if (!folded.containsAll(REQUIRED.map { it.lowercase(Locale.ROOT) })) invalid("Required raw resources missing")
        // Reject file-directory aliases even without extracting to disk.
        for (e in central) {
            val parts=e.path.split('/')
            for (i in 1 until parts.size) if (parts.take(i).joinToString("/").lowercase(Locale.ROOT) in folded)
                invalid("Bundle file/directory collision")
        }
        var expectedLocal=0
        var manifest: ByteArray?=null
        var watchfaceFound=false
        var pickerFound=false
        var watchInfoFound=false
        var licenseFound=false
        var noticeFound=false
        val resources=ArrayList<ResourceBlob>(count-1)
        for (e in central) {
            val p=e.local
            if(p!=expectedLocal || p.toLong()+30>cOff || z.u32(p)!=0x04034b50L) invalid("ZIP local headers out of sequence or truncated")
            if(z.u16(p+4)!=e.version || z.u16(p+6)!=e.flags || z.u16(p+8)!=e.method || z.u16(p+10)!=e.time ||
                z.u16(p+12)!=e.date || z.u32(p+14)!=e.crc || z.u32(p+18)!=e.packed.toLong() ||
                z.u32(p+22)!=e.unpacked.toLong() || z.u16(p+28)!=0) invalid("Central/local ZIP metadata mismatch")
            val nameLen=z.u16(p+26)
            if(p.toLong()+30+nameLen>cOff || z.ascii(p+30,nameLen)!=e.path) invalid("Central/local name mismatch")
            val dataStart=p+30+nameLen
            val localEnd=dataStart.toLong()+e.packed
            if(localEnd>cOff) invalid("ZIP entry overlaps central directory")
            expectedLocal=localEnd.toInt()
            val data=if(e.method==0) bytes.copyOfRange(dataStart,expectedLocal) else inflate(bytes,dataStart,e.packed,e.unpacked)
            if(CRC32().apply{update(data)}.value!=e.crc) invalid("ZIP CRC mismatch")
            if(e.path.endsWith(".xml") && e.path!="AndroidManifest.xml" && e.path!="res/xml/watch_face_info.xml") verifyResourceXml(data,e.path)
            when(e.path) {
                FASTWWF_PROFILE_ASSET -> verifyProfile(data,entry.watchfaceSha256)
                "AndroidManifest.xml" -> {
                    verifyHash(data,entry.manifestSha256)
                    verifyManifest(data,entry)
                    manifest=data
                }
                "res/raw/watchface.xml" -> { verifyHash(data,entry.watchfaceSha256);watchfaceFound=true }
                "res/xml/watch_face_info.xml" -> { verifyPickerInfo(data);watchInfoFound=true }
                "res/drawable-nodpi/preview.png" -> {
                    verifyHash(data,entry.preview.sha256)
                    if(data.size.toLong()!=entry.preview.byteCount) invalid("Embedded preview size mismatch")
                    verifyPng(data,entry.preview.width,entry.preview.height,limits);pickerFound=true
                }
                "assets/licenses/GPL-3.0.txt" -> licenseFound=true
                "assets/licenses/WATCH-FACES-NOTICE.txt" -> noticeFound=true
            }
            if(e.path!="AndroidManifest.xml") resources.add(ResourceBlob(e.path,data,sha256(data)))
        }
        if(expectedLocal!=cOff || manifest==null || !watchfaceFound || !pickerFound || !watchInfoFound || !licenseFound || !noticeFound)
            invalid("Incomplete raw resource bundle")
        return RawFace(manifest,Collections.unmodifiableList(resources),entry.manifestSha256)
    }

    private fun inflate(bytes: ByteArray, offset: Int, packed: Int, size: Int): ByteArray {
        val result=ByteArray(size)
        val inflater=Inflater(true)
        try {
            inflater.setInput(bytes,offset,packed)
            var at=0
            val scratch=ByteArray(1)
            while(!inflater.finished()) {
                val n=if(at<size) inflater.inflate(result,at,size-at) else inflater.inflate(scratch)
                if(at==size && n>0) invalid("ZIP expanded beyond declared entry size")
                at+=n
                if(n==0 && !inflater.finished()) {
                    if(inflater.needsDictionary() || inflater.needsInput()) invalid("Truncated or dictionary ZIP deflate stream")
                    invalid("ZIP inflater made no progress")
                }
            }
            if(at!=size || inflater.remaining!=0) invalid("ZIP deflate stream size or trailing input mismatch")
            return result
        } catch(e: DataFormatException) {
            throw CatalogueException("Invalid ZIP deflate stream",e)
        } finally {
            inflater.end()
        }
    }
}

private fun be32(bytes: ByteArray, at: Int): Long {
    if (at<0 || at.toLong()+4>bytes.size) invalid("Truncated PNG")
    return ((bytes[at].toLong() and 255) shl 24) or ((bytes[at+1].toLong() and 255) shl 16) or
        ((bytes[at+2].toLong() and 255) shl 8) or (bytes[at+3].toLong() and 255)
}

/** Does not instantiate an image decoder. Verify bounded dimensions, PNG
 * chunk framing and CRC, and reject APNG or compressed text metadata. */
internal fun verifyPng(bytes: ByteArray, width: Int, height: Int, limits: CatalogueLimits) {
    val signature=byteArrayOf(0x89.toByte(),0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a)
    if(bytes.size !in 33..limits.maxPreviewBytes || !bytes.copyOfRange(0,8).contentEquals(signature)) invalid("Invalid PNG signature or size")
    var at=8
    var chunks=0
    var sawIdat=false
    var ended=false
    while(at<bytes.size) {
        if(at.toLong()+12>bytes.size || ++chunks>4096) invalid("PNG chunk limit or truncation")
        val length=be32(bytes,at)
        if(length>bytes.size.toLong()-at-12) invalid("PNG chunk exceeds file")
        val n=length.toInt()
        val type=String(bytes,at+4,4,Charsets.US_ASCII)
        if(!type.matches(Regex("[A-Za-z]{4}"))) invalid("Invalid PNG chunk type")
        val crc=CRC32().apply{update(bytes,at+4,n+4)}.value
        if(crc!=be32(bytes,at+8+n)) invalid("PNG chunk CRC mismatch")
        when(type) {
            "IHDR" -> {
                if(chunks!=1 || n!=13 || be32(bytes,at+8)!=width.toLong() || be32(bytes,at+12)!=height.toLong() ||
                    width !in 1..2048 || height !in 1..2048 || width.toLong()*height>limits.maxPreviewPixels) invalid("PNG dimensions or IHDR mismatch")
                val bit=bytes[at+16].toInt() and 255
                val color=bytes[at+17].toInt() and 255
                val bits=when(color){0->setOf(1,2,4,8,16);2,4,6->setOf(8,16);3->setOf(1,2,4,8);else->emptySet()}
                if(bit !in bits || bytes[at+18].toInt()!=0 || bytes[at+19].toInt()!=0 || bytes[at+20].toInt() !in 0..1)
                    invalid("Invalid PNG IHDR encoding")
            }
            "IDAT" -> { if(chunks==1) invalid("PNG missing IHDR");sawIdat=true }
            "IEND" -> { if(n!=0 || !sawIdat || at+12!=bytes.size) invalid("Invalid PNG end");ended=true }
            "acTL","fcTL","fdAT","zTXt","iTXt","iCCP" -> invalid("Unsupported animated or compressed metadata PNG")
            else -> if(chunks==1 || (type[0].isUpperCase() && type!="PLTE")) invalid("Unsupported critical PNG chunk")
        }
        at+=12+n
    }
    if(!ended||at!=bytes.size) invalid("Missing PNG end")
}

/** A profile is data, never loaded as executable code; the compiler's
 * DataProfile parser performs its full operation-level validation. */
private fun verifyProfile(bytes: ByteArray, sourceDigest: String) {
    if(bytes.size !in 1..MAX_PROFILE) invalid("Compatibility profile size limit")
    val text=utf8(bytes)
    if('\u0000' in text || '\r' in text) invalid("Invalid profile encoding")
    val header=text.substringBefore('\n').split('\t')
    if(header.size!=4 || header[0]!="FASTWWF_PROFILE" || header[1]!="1" || header[2]!=sourceDigest || header[3].length>2048)
        invalid("Invalid or stale FastWWF profile header")
    val name=try { utf8(Base64.getDecoder().decode(header[3])) }
        catch(e:Exception) { throw CatalogueException("Invalid FastWWF profile name",e) }
    if(name.isBlank() || name.length>256 || name.any{it.code<32}) invalid("Invalid FastWWF profile name")
    var count=0
    for(line in text.lineSequence().drop(1)){
        if(line.isEmpty())continue
        if(++count>10_000 || line.substringBefore('\t') !in setOf("R","E","X"))
            invalid("Malformed profile operation framing")
    }
    if(count<1)invalid("Empty compatibility profile")
}
