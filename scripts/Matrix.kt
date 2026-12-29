// SPDX-License-Identifier: Apache-2.0
import studio.sysrv.fastwwf.*
import java.io.File
import java.security.MessageDigest

fun escape(s:String)=buildString{ append('"');for(c in s)when(c){'"'->append("\\\"");'\\'->append("\\\\");'\n'->append("\\n");'\r'->append("\\r");'\t'->append("\\t");else->if(c.code<32)append("\\u%04x".format(c.code)) else append(c)};append('"') }
fun sha(b:ByteArray)=MessageDigest.getInstance("SHA-256").digest(b).joinToString(""){"%02x".format(it.toInt() and 255)}
fun main(args:Array<String>){
 val base=File(args[0]);val out=File(args[1]);out.mkdirs()
 val profiles=File(args[2])
 val rows=mutableListOf<String>()
 for(face in base.listFiles()!!.filter{File(it,"res/raw/watchface.xml").isFile}.sortedBy{it.name}){
  val xml=File(face,"res/raw/watchface.xml").readBytes()
  val id=Regex("\"id\"\\s*:\\s*\"([^\"]+)\"").find(File(face,"face.json").readText())?.groupValues?.get(1)?:face.name.lowercase()
  val profileFile=File(profiles,"${face.name}/compatibility/fastwwf-profile.tsv")
  val opts=LoweringOptions(allowLossy=true,profile=if(profileFile.isFile)DataProfile.parse(profileFile.readBytes()) else null)
  for (v in WffVersion.entries){
   val start=System.nanoTime();val result=Compiler.lower(xml,v,opts)
   val ms=(System.nanoTime()-start)/1_000_000
   val path=File(out,"${face.name}/v${v.number}.xml")
   if(result.success){path.parentFile.mkdirs();path.writeBytes(result.xml!!)}
   val diag=result.diagnostics.joinToString("; "){it.code+":"+it.message}
   println("${face.name} v${v.number} ${result.success} exact=${result.exact} bytes=${result.xml?.size ?:0} ${ms}ms ${diag.take(300)}")
   rows+="{\"id\":${escape(id)},\"face\":${escape(face.name)},\"source_sha256\":${escape(sha(xml))},\"wff_version\":${v.number},\"api_level\":${v.apiLevel},\"lowered\":${result.success},\"exact\":${result.exact},\"output_sha256\":${result.xml?.let{escape(sha(it))}?:"null"},\"diagnostics\":[${result.diagnostics.joinToString(","){d->"{\"severity\":${escape(d.severity.name)},\"code\":${escape(d.code)},\"message\":${escape(d.message)},\"count\":${d.count},\"location\":${d.location?.let(::escape)?:"null"}}"}}]}"
  }
 }
 File(out,"lowering.json").writeText("["+rows.joinToString(",\n")+"]\n")
}
