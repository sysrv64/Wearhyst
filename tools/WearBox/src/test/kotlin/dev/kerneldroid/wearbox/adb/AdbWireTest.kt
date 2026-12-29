// SPDX-License-Identifier: Apache-2.0
// Copyright (c) 2026 WearBox contributors

package dev.kerneldroid.wearbox.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class AdbWireTest {

    @Test
    fun `round-trips a CNXN message with payload`() {
        val payload = "host::wearbox\u0000".toByteArray()
        val out = ByteArrayOutputStream()
        AdbWire.write(out, AdbWire.A_CNXN, AdbWire.A_VERSION, 256 * 1024, payload)

        val message = AdbWire.read(ByteArrayInputStream(out.toByteArray()))
        assertNotNull(message)
        assertEquals(AdbWire.A_CNXN, message!!.command)
        assertEquals(AdbWire.A_VERSION, message.arg0)
        assertEquals(256 * 1024, message.arg1)
        assertArrayEquals(payload, message.data)
    }

    @Test
    fun `round-trips an empty payload`() {
        val out = ByteArrayOutputStream()
        AdbWire.write(out, AdbWire.A_CLSE, 1, 2, ByteArray(0))
        val message = AdbWire.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(AdbWire.A_CLSE, message!!.command)
        assertEquals(0, message.dataLength)
    }

    @Test
    fun `rejects a corrupted CRC`() {
        val out = ByteArrayOutputStream()
        AdbWire.write(out, AdbWire.A_WRTE, 1, 2, "hello".toByteArray())
        val bytes = out.toByteArray()
        bytes[24] = 'X'.code.toByte() // corrupt payload
        val read = runCatching { AdbWire.read(ByteArrayInputStream(bytes)) }
        assert(read.isFailure) { "corrupted payload must fail CRC check" }
    }

    @Test
    fun `rejects a bad magic`() {
        val out = ByteArrayOutputStream()
        AdbWire.write(out, AdbWire.A_OKAY, 1, 2, ByteArray(0))
        val bytes = out.toByteArray()
        bytes[20] = 0 // break magic (bytes 20..23)
        val read = runCatching { AdbWire.read(ByteArrayInputStream(bytes)) }
        assert(read.isFailure) { "bad magic must be rejected" }
    }

    @Test
    fun `returns null on clean EOF`() {
        assertNull(AdbWire.read(ByteArrayInputStream(ByteArray(0))))
    }

    @Test
    fun `tag prints the ASCII command name`() {
        assertEquals("CNXN", AdbWire.Message(AdbWire.A_CNXN, 0, 0, ByteArray(0)).tag)
        assertEquals("AUTH", AdbWire.Message(AdbWire.A_AUTH, 0, 0, ByteArray(0)).tag)
    }
}