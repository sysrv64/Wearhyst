// SPDX-License-Identifier: Apache-2.0
// Host sample benchmark only. Compile beside Png.kt and Tuck.kt; pass PNG paths.
package studio.sysrv.wearopt.qa
import studio.sysrv.wearopt.Tuck
import studio.sysrv.wearopt.TuckOptions
import java.io.File
import kotlin.system.measureTimeMillis
fun main(args:Array<String>){
    var totalBefore=0L; var totalAfter=0L; var changed=0
    println("Portable exact PNG sample; JVM heap constrained; not Android runtime benchmark")
    for(arg in args){
        val file=File(arg);val input=file.readBytes()
        val options=TuckOptions(maxWorkingBytes=96L*1024*1024)
        var output= Tuck.optimizePng(byteArrayOf(1),options)
        val ms=measureTimeMillis{output=Tuck.optimizePng(input,options)}
        check(output.bytes.size<=input.size)
        if(output.changed){
            check(output.rgbaSha256!=null)
            check(Tuck.optimizePng(output.bytes,options).rgbaSha256==output.rgbaSha256)
            changed++
        }
        totalBefore+=input.size;totalAfter+=output.bytes.size
        val name=file.parentFile.parentFile.parentFile.name+"/"+file.name
        println("$name\t${input.size}\t${output.bytes.size}\t${ms}ms\t${output.method}\t${output.reason ?: ""}")
    }
    println("PASS ${args.size} files, $changed changed; $totalBefore -> $totalAfter bytes; saved ${totalBefore-totalAfter}")
}
