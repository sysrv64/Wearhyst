// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearopt

import java.io.ByteArrayInputStream
import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.concurrent.*
import java.util.HexFormat
import javax.imageio.ImageIO
import kotlin.io.path.*

internal fun sha(bytes:ByteArray):String=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
private fun digest(p:Path):String {
    val d=MessageDigest.getInstance("SHA-256")
    Files.newInputStream(p,LinkOption.NOFOLLOW_LINKS).use{ input->val b=ByteArray(65536);while(true){val n=input.read(b);if(n<0)break;d.update(b,0,n)}}
    return HexFormat.of().formatHex(d.digest())
}
private fun json(s:String):String=buildString {
    append('"');for(c in s)when(c){'"'->append("\\\"");'\\'->append("\\\\");'\n'->append("\\n");'\r'->append("\\r");'\t'->append("\\t");else->if(c.code<32)append("\\u%04x".format(c.code))else append(c)};append('"')
}
internal fun independentEqual(a:ByteArray,b:ByteArray):Boolean {
    val x=ImageIO.read(ByteArrayInputStream(a))?:return false
    val y=ImageIO.read(ByteArrayInputStream(b))?:return false
    if(x.width!=y.width||x.height!=y.height)return false
    val rowA=IntArray(x.width);val rowB=IntArray(x.width)
    for(row in 0 until x.height){
        x.getRGB(0,row,x.width,1,rowA,0,x.width);y.getRGB(0,row,y.width,1,rowB,0,y.width)
        if(!rowA.contentEquals(rowB))return false
    }
    return true
}
private fun directRgbaMatches(source:Png.Raster, candidate:ByteArray):Boolean {
    val decoded=ImageIO.read(ByteArrayInputStream(candidate))?:return false
    if(decoded.width!=source.width||decoded.height!=source.height)return false
    val row=IntArray(source.width)
    for(y in 0 until source.height) {
        decoded.getRGB(0,y,source.width,1,row,0,source.width)
        for(x in 0 until source.width) {
            val v=row[x];val i=(y*source.width+x)*4
            if(source.rgba[i]!=(v ushr 16).toByte()||source.rgba[i+1]!=(v ushr 8).toByte()||
                source.rgba[i+2]!=v.toByte()||source.rgba[i+3]!=(v ushr 24).toByte())return false
        }
    }
    return true
}
internal data class Codecs(val cwebp:Path,val dwebp:Path)
private fun executable(name:String, dir:Path?):Path? {
    val suffix=if(System.getProperty("os.name").lowercase().contains("win"))".exe" else ""
    val paths=if(dir!=null)listOf(dir)else System.getenv("PATH").orEmpty().split(java.io.File.pathSeparator).filter{it.isNotBlank()}.map{Path.of(it)}
    return paths.map{it.resolve(name+suffix)}.firstOrNull{Files.isRegularFile(it)&&Files.isExecutable(it)}?.toAbsolutePath()
}
/** External codec runs only on selected static, profile-free PNG copies. Bounded time and output. */
private fun deflatedSize(data:ByteArray):Long {
    val d=java.util.zip.Deflater(9,true)
    try {
        d.setInput(data); d.finish()
        val buffer=ByteArray(65536);var total=0L
        while(!d.finished()) { val n=d.deflate(buffer);check(n>0);total+=n }
        return total
    } finally { d.end() }
}
private fun runCodec(args:List<String>,log:Path):Boolean {
    val p=ProcessBuilder(args).redirectErrorStream(true).redirectOutput(log.toFile()).start()
    try {
        if(!p.waitFor(45,TimeUnit.SECONDS)){p.destroyForcibly();p.waitFor(5,TimeUnit.SECONDS);return false}
        return p.exitValue()==0
    } finally {if(p.isAlive)p.destroyForcibly()}
}
data class Choice(val bytes:ByteArray,val method:String,val pixels:String?,val webp:Boolean=false,val reason:String?=null)
internal fun optimizeBytes(data:ByteArray, deep:Boolean, codecs:Codecs?, webpAllowed:Boolean, work:Path):Choice {
    val original=Choice(data,"original",null)
    val image=try{Png.decode(data)}catch(e:Exception){return original.copy(reason="unsupported or invalid PNG: "+(e.message?:e.javaClass.simpleName))}
    val pixelDigest=sha(image.rgba)
    // Compressed profile/text metadata could itself be a decompression bomb. Keep unchanged.
    if(image.chunks.any{it.type in setOf("iCCP","zTXt","iTXt")||it.type !in setOf("IDAT","IHDR","IEND")&&it.bytes.size>1_048_576})
        return original.copy(pixels=pixelDigest,reason="compressed or large ancillary metadata kept untouched")
    var result=original.copy(pixels=pixelDigest)
    try {
        val png=Png.optimize(data,image,deep)
        if(png.bytes.size<data.size && deflatedSize(png.bytes)<deflatedSize(data) && independentEqual(data,png.bytes))result=Choice(png.bytes,png.method,pixelDigest)
    }catch(e:Exception){result=result.copy(reason="PNG candidate not accepted: "+(e.message?:e.javaClass.simpleName))}
    if(codecs!=null&&webpAllowed&&image.plain&&image.chunks.all{it.type in setOf("IHDR","IDAT","IEND")}&&result.bytes.size>=512){
        val dir=Files.createTempDirectory(work,"codec-")
        try{
            val src=dir.resolve("input.png");val dest=dir.resolve("output.webp");val decoded=dir.resolve("decoded.png");val log=dir.resolve("codec.log")
            Files.write(src,data)
            if(runCodec(listOf(codecs.cwebp.toString(),"-lossless","-exact","-z",if(deep)"8" else "6",src.toString(),"-o",dest.toString()),log)
                && Files.isRegularFile(dest) && Files.size(dest) in 1 until result.bytes.size.toLong()
                && runCodec(listOf(codecs.dwebp.toString(),dest.toString(),"-o",decoded.toString()),log)
                && Files.isRegularFile(decoded)&&Files.size(decoded)<=Png.MAX_FILE){
                val decodedBytes=Files.readAllBytes(decoded)
                val roundtrip=Png.decode(decodedBytes)
                val candidate=Files.readAllBytes(dest)
                if(image.samePixels(roundtrip)&&independentEqual(data,decodedBytes)&&directRgbaMatches(image,candidate)&&deflatedSize(candidate)+2<deflatedSize(result.bytes))
                    result=Choice(candidate,"webp-lossless-exact",pixelDigest,true)
                else result=result.copy(reason="WebP direct host or native roundtrip differed; kept PNG")
            }
        }catch(e:Exception){result=result.copy(reason="WebP candidate not accepted: "+(e.message?:e.javaClass.simpleName))}
        finally{deleteTree(dir)}
    }
    return result
}
internal fun deleteTree(root:Path){
    if(!Files.exists(root,LinkOption.NOFOLLOW_LINKS))return
    Files.walkFileTree(root,object:SimpleFileVisitor<Path>(){
        override fun visitFile(file:Path,attrs:BasicFileAttributes):FileVisitResult{Files.delete(file);return FileVisitResult.CONTINUE}
        override fun postVisitDirectory(dir:Path,exc:java.io.IOException?):FileVisitResult{if(exc!=null)throw exc;Files.delete(dir);return FileVisitResult.CONTINUE}
    })
}
internal data class Snapshot(val relative:Path,val size:Long,val hash:String)
private val ignoredDirs=setOf(".git",".gradle","node_modules","__pycache__","build",".idea",".cache")
private fun inventory(root:Path,copy:Path?=null):List<Snapshot>{
    val rows=mutableListOf<Snapshot>()
    Files.walkFileTree(root,object:SimpleFileVisitor<Path>(){
        override fun preVisitDirectory(dir:Path,attrs:BasicFileAttributes):FileVisitResult {
            if(dir!=root&&dir.fileName.toString() in ignoredDirs)return FileVisitResult.SKIP_SUBTREE
            require(!attrs.isSymbolicLink)
            if(copy!=null)Files.createDirectories(copy.resolve(root.relativize(dir)))
            return FileVisitResult.CONTINUE
        }
        override fun visitFile(file:Path,attrs:BasicFileAttributes):FileVisitResult{
            require(attrs.isRegularFile&&!attrs.isSymbolicLink){"Non-regular source file: $file"}
            val rel=root.relativize(file)
            require(rel.all{part->part.toString().none{it=='\n'||it=='\r'||it=='\\'}}){"Unsupported file name: $rel"}
            val name=file.fileName.toString().lowercase()
            require(!name.endsWith(".keystore")&&!name.endsWith(".jks")&&!name.endsWith(".p12")&&!name.endsWith(".pem")&&!name.endsWith(".key")){"Signing material must stay outside source: $rel"}
            if(name.endsWith(".apk")||name.endsWith(".aab")||name.endsWith(".pyc")||rel.toString()=="optimizer-report.json"||rel.toString()=="OPTIMIZATION.md")return FileVisitResult.CONTINUE
            val hash=digest(file)
            if(copy!=null){
                val dst=copy.resolve(rel);Files.copy(file,dst,StandardCopyOption.COPY_ATTRIBUTES,LinkOption.NOFOLLOW_LINKS)
                require(Files.isRegularFile(dst,LinkOption.NOFOLLOW_LINKS)){"Source was replaced by a link: $rel"}
                require(digest(dst)==hash){"Source changed during copying: $rel"}
            }
            rows.add(Snapshot(rel,attrs.size(),hash))
            return FileVisitResult.CONTINUE
        }
    })
    return rows.sortedBy{it.relative.toString()}
}
private fun slash(p:Path)=p.joinToString("/") { it.toString() }
internal data class Item(val path:String,val dest:String,val before:Long,val after:Long,val inputHash:String,
                         val outputHash:String,val method:String,val pixels:String?,val reason:String?){
    fun jsonLine()="""{"path":${json(path)},"output":${json(dest)},"before":$before,"after":$after,"input_sha256":${json(inputHash)},"output_sha256":${json(outputHash)},"rgba_sha256":${pixels?.let(::json)?:"null"},"method":${json(method)},"reason":${reason?.let(::json)?:"null"}}"""
}
internal data class Options(val source:Path,val output:Path,val jobs:Int=4,val deep:Boolean=false,
                            val codec:String="png",val webpDir:Path?=null)
private fun isPngResource(rel:Path):Boolean {
    return rel.nameCount==4&&rel.getName(1).toString()=="res"&&rel.getName(2).toString().startsWith("drawable")
        &&rel.fileName.toString().endsWith(".png")&&!rel.fileName.toString().endsWith(".9.png")
        && !rel.fileName.toString().startsWith("preview") && !rel.fileName.toString().startsWith("editor_")
}
internal fun execute(opt:Options):List<Item>{
    require(opt.jobs in 1..8)
    val source=opt.source.toRealPath()
    require(Files.isDirectory(source)&&Files.isRegularFile(source.resolve("catalog.json"),LinkOption.NOFOLLOW_LINKS)){"Expected Wear-Collection-Source with catalog.json"}
    val requested=opt.output.toAbsolutePath().normalize()
    val parent=requested.parent.toRealPath()
    val out=parent.resolve(requested.fileName)
    require(!Files.exists(out,LinkOption.NOFOLLOW_LINKS)&&!out.startsWith(source)&&!source.startsWith(out)){"Output must be a new directory outside the source"}
    val codecs=if(opt.codec=="png")null else {
        val c=executable("cwebp",opt.webpDir);val d=executable("dwebp",opt.webpDir)
        if(c!=null&&d!=null&&ImageIO.getImageReadersByFormatName("WebP").hasNext())Codecs(c,d)else{
            require(opt.codec!="webp"&&opt.webpDir==null){"cwebp, dwebp and Verity-compatible direct WebP ImageIO decoder all required"}
            System.err.println("WebP tools/host decoder not found; using Kotlin PNG-only mode.");null
        }
    }
    val root=Files.createTempDirectory(parent,".wearopt-")
    var published=false
    val stage=root.resolve("stage");val work=root.resolve("work")
    Files.createDirectories(work)
    try{
        val inputs=inventory(source,stage)
        val targets=inputs.filter{isPngResource(it.relative)&&Files.isRegularFile(stage.resolve(it.relative.getName(0)).resolve("AndroidManifest.xml"))}
        // A face may intentionally contain only preserved previews or WebP assets.
        println("Optimizing ${targets.size} PNG resources; ${opt.jobs} workers; ${if(codecs==null)"PNG" else "PNG + exact WebP"}")
        val groups=targets.groupBy{it.hash}
        val pool=Executors.newFixedThreadPool(opt.jobs)
        val done=java.util.concurrent.atomic.AtomicInteger(0)
        // Files with the same encoded bytes share optimization. WebP is excluded for previews,
        // density-qualified drawables, and any pre-existing same-basename sibling.
        val tasks=groups.values.flatMap{same->same.groupBy{s->
            val p=stage.resolve(s.relative)
            val stem=p.fileName.toString().removeSuffix(".png")
            val other=p.resolveSibling(stem+".webp")
            s.relative.getName(2).toString()=="drawable-nodpi"&&stem!="preview"&&!Files.exists(other,LinkOption.NOFOLLOW_LINKS)
                && Files.list(p.parent).use{stream->stream.noneMatch{q->q!=p&&q.fileName.toString().substringBeforeLast('.')==stem}}
        }.entries.map{(allow, group)->Callable{
            val first=group.first()
            val data=if(first.size<=Png.MAX_FILE)Files.readAllBytes(stage.resolve(first.relative))else null
            val choice=if(data!=null)optimizeBytes(data,opt.deep,codecs,allow,work)else null
            val result=group.map{s->
                val path=stage.resolve(s.relative)
                if(choice==null||choice.method=="original"){
                    Item(slash(s.relative),slash(s.relative),s.size,s.size,s.hash,s.hash,"original",choice?.pixels,choice?.reason?:if(data==null)"file too large" else null)
                }else{
                    require(choice.bytes.size < s.size)
                    val dest=if(choice.webp)path.resolveSibling(path.fileName.toString().removeSuffix(".png")+".webp")else path
                    if(choice.webp){Files.write(dest,choice.bytes,StandardOpenOption.CREATE_NEW);Files.delete(path)}
                    else Files.write(path,choice.bytes,StandardOpenOption.TRUNCATE_EXISTING)
                    Item(slash(s.relative),slash(stage.relativize(dest)),s.size,choice.bytes.size.toLong(),s.hash,sha(choice.bytes),choice.method,choice.pixels,choice.reason)
                }
            }
            val n=done.addAndGet(group.size)
            if(n%100<group.size||n==targets.size)println("  $n/${targets.size}")
            result
        }}}
        val items=try{pool.invokeAll(tasks).flatMap{it.get()}.sortedBy{it.path}}
            finally{pool.shutdownNow();require(pool.awaitTermination(60,TimeUnit.SECONDS)){"Worker shutdown timed out"}}
        require(inventory(source)==inputs){"Original source changed during optimization; no output published"}
        val byPath=items.associateBy{it.path}
        require(byPath.size==items.size&&items.map{it.dest}.distinct().size==items.size)
        // Independently verify the entire copied snapshot, not just images.
        val staged=inventory(stage).associateBy{slash(it.relative)}
        require(staged.size==inputs.size){"Unexpected staged entries"}
        for(input in inputs){
            val rel=slash(input.relative);val item=byPath[rel]
            val actual=staged[item?.dest?:rel]?:error("Missing staged file: $rel")
            require(actual.hash==(item?.outputHash?:input.hash)&&actual.size==(item?.after?:input.size)){"Staged file failed integrity check: $rel"}
        }
        val before=items.sumOf{it.before};val after=items.sumOf{it.after}
        val changed=items.count{it.method!="original"}
        val webps=items.count{it.method=="webp-lossless-exact"}
        val report="""{"schema":1,"kotlin":"2.5.0","mode":${json(opt.codec)},"resources":${items.size},"changed":$changed,"webp":$webps,"input_bytes":$before,"output_bytes":$after,"saved_bytes":${before-after},"items":[
${items.joinToString(",\n"){it.jsonLine()}}
]}
"""
        stage.resolve("optimizer-report.json").writeText(report)
        stage.resolve("OPTIMIZATION.md").writeText("""# Tuck
Generated build copy, original source untouched. $changed of ${items.size} PNG resources changed. $webps exact WebP conversions.
Static drawable bytes: $before → $after (saved ${before-after}). Every changed PNG / WebP roundtrip was checked for equal dimensions and RGBA samples including fully transparent RGB. PNG ancillary metadata preserved. Java ImageIO independently compared the original and decoded candidate.
This copy is intended for building. Do not run authoring generators here with WebP conversions; make edits in the original and optimize again.
Existing verification records describe pre-optimization APKs; rebuild and run the official WFF validator and memory evaluator on the optimized copy before release. Disk reduction is not equivalent to decoded RAM reduction.
See optimizer-report.json for per-resource hashes and decisions.
""")
        // Refresh the collection's checksums, including the optimizer evidence.
        val manifest=stage.resolve("SHA256SUMS")
        val files=Files.walk(stage).use{stream->stream.filter{Files.isRegularFile(it)&&it!=manifest}.sorted().toList()}
        manifest.writeText(files.joinToString(""){p->"${digest(p)}  ./${slash(stage.relativize(p))}\n"})
        require(!Files.exists(out,LinkOption.NOFOLLOW_LINKS)){"Output appeared during optimization"}
        Files.move(stage,out)
        published=true
        println("Saved ${before-after} bytes (${"%.2f".format(java.util.Locale.ROOT,if(before==0L)0.0 else 100.0*(before-after)/before)}%) in static PNG resources; $changed changed; $webps WebP.")
        println("Output: $out")
        return items
    }finally{deleteTree(root);if(!published)System.err.println("No optimized directory was published; original source untouched.")}
}
fun main(args:Array<String>){
    ImageIO.setUseCache(false)
    val help="""Tuck 0.1.0 — Kotlin 2.5.0
Usage: java -jar tuck.jar [--source Wear-Collection-Source]
       [--out Wear-Collection-Optimized] [--jobs 1..8] [--deep]
       [--codec png|auto|webp] [--webp-dir PATH]
Default: auto uses optional cwebp/dwebp if found; otherwise pure Kotlin PNG optimization.
--codec webp requires both tools and permits exact WebP for eligible static drawable-nodpi resources.
Creates a new build copy; refuses existing output. No source edits. Read README for WFF build validation."""
    if(args.contentEquals(arrayOf("--version"))){println("Tuck 0.1.0 (Kotlin 2.5.0)");return}
    if(args.any{it=="--help"||it=="-h"}){println(help);return}
    try{
        var source=Path.of("Wear-Collection-Source");var out:Path?=null;var jobs=minOf(4,Runtime.getRuntime().availableProcessors());var deep=false;var codec="auto";var webp:Path?=null
        var i=0;fun value():String{require(i+1<args.size){"Missing value for ${args[i]}"};return args[++i]}
        while(i<args.size){when(val a=args[i]){
            "--source"->source=Path.of(value());"--out"->out=Path.of(value());"--jobs"->jobs=value().toInt()
            "--deep"->deep=true;"--codec"->codec=value();"--webp-dir"->webp=Path.of(value());else->error("Unknown argument: $a")
        };i++}
        require(codec in setOf("png","auto","webp"));require(webp==null||codec!="png")
        val output=out?:source.toAbsolutePath().normalize().resolveSibling("Wear-Collection-Optimized")
        execute(Options(source,output,jobs,deep,codec,webp))
    }catch(e:Exception){System.err.println("ERROR: ${e.message?:e.javaClass.simpleName}");kotlin.system.exitProcess(2)}
}
