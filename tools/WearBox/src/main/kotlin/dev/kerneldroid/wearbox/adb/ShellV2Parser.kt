// SPDX-License-Identifier: Apache-2.0
package dev.kerneldroid.wearbox.adb

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** shell,v2 is a byte stream; ADB WRTE boundaries are unrelated to its frame boundaries. */
internal class ShellV2Parser(private val maxOutputBytes:Int=2*1024*1024) {
    private val header=ByteArray(5)
    private var headerSize=0
    private var kind=-1
    private var remaining=0
    private var stdout=ByteArrayOutputStream()
    private var stderr=ByteArrayOutputStream()
    var exitCode:Int=-1
        private set

    @Throws(IOException::class)
    fun feed(bytes:ByteArray) {
        var offset=0
        while(offset<bytes.size) {
            if(exitCode>=0)throw IOException("Unexpected shell data after exit")
            if(headerSize<5){
                val n=minOf(bytes.size-offset,5-headerSize)
                bytes.copyInto(header,headerSize,offset,offset+n)
                headerSize+=n;offset+=n
                if(headerSize<5)return
                kind=header[0].toInt() and 255
                remaining=ByteBuffer.wrap(header,1,4).order(ByteOrder.LITTLE_ENDIAN).int
                if(remaining<0 || remaining>maxOutputBytes)throw IOException("Invalid shell frame size")
                when(kind) {
                    AdbWire.ID_STDOUT,AdbWire.ID_STDERR -> {
                        if(remaining>maxOutputBytes-stdout.size()-stderr.size())throw IOException("Shell output limit exceeded")
                    }
                    AdbWire.ID_EXIT -> if(remaining!=1)throw IOException("Invalid shell exit frame")
                    else -> throw IOException("Unknown shell response packet")
                }
                if(remaining==0){headerSize=0;continue}
            }
            val n=minOf(remaining,bytes.size-offset)
            if(n==0)return
            when(kind){
                AdbWire.ID_STDOUT -> stdout.write(bytes,offset,n)
                AdbWire.ID_STDERR -> stderr.write(bytes,offset,n)
                AdbWire.ID_EXIT -> exitCode=bytes[offset].toInt() and 255
            }
            remaining-=n;offset+=n
            if(remaining==0)headerSize=0
        }
    }

    fun result():ShellResult=ShellResult(
        stdout.toByteArray().toString(Charsets.UTF_8),
        stderr.toByteArray().toString(Charsets.UTF_8),
        exitCode
    )
}
