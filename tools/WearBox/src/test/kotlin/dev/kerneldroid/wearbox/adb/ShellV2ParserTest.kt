// SPDX-License-Identifier: Apache-2.0
package dev.kerneldroid.wearbox.adb

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class ShellV2ParserTest {
    private fun frame(id:Int,payload:ByteArray)=ByteBuffer.allocate(5+payload.size)
        .order(ByteOrder.LITTLE_ENDIAN).put(id.toByte()).putInt(payload.size).put(payload).array()

    @Test fun everyPossibleFragmentationMaintainsUtf8AndExit() {
        val wire=frame(1,"часики".toByteArray())+frame(2,"warning".toByteArray())+frame(3,byteArrayOf(0))
        for(split in 1 until wire.size) {
            val p=ShellV2Parser()
            p.feed(wire.copyOfRange(0,split));p.feed(wire.copyOfRange(split,wire.size))
            assertEquals(ShellResult("часики","warning",0),p.result())
        }
        val p=ShellV2Parser()
        wire.forEach{p.feed(byteArrayOf(it))}
        assertEquals(ShellResult("часики","warning",0),p.result())
    }
    @Test fun absentExitIsNotSuccess() {
        val parser=ShellV2Parser()
        parser.feed(frame(1,"partial".toByteArray()))
        assertFalse(parser.result().succeeded)
    }
    @Test fun malformedOrResourceExhaustingFrameIsRejected() {
        for(frame in listOf(
            byteArrayOf(1,-1,-1,-1,-1),
            frame(9,byteArrayOf(0)),
            frame(3,byteArrayOf(0,0)),
            frame(1,ByteArray(33)),
            frame(1,ByteArray(24))+frame(2,ByteArray(9)),
            frame(3,byteArrayOf(0))+frame(1,byteArrayOf(1))
        )){
            assertThrows(IOException::class.java){ShellV2Parser(32).feed(frame)}
        }
    }
}
