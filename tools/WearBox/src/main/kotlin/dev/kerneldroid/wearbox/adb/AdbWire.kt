// Wearhyst adaptation of WearBox, Copyright (c) 2026 WearBox contributors (Apache-2.0).
package dev.kerneldroid.wearbox.adb

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

object AdbWire {
    const val A_SYNC = 0x434e5953
    const val A_CNXN = 0x4e584e43
    const val A_AUTH = 0x48545541
    const val A_OPEN = 0x4e45504f
    const val A_OKAY = 0x59414b4f
    const val A_CLSE = 0x45534c43
    const val A_WRTE = 0x45545257

    const val A_VERSION = 0x01000000
    const val MAX_PAYLOAD = 1 shl 20

    const val ADB_AUTH_TOKEN = 1
    const val ADB_AUTH_SIGNATURE = 2
    const val ADB_AUTH_RSAPUBLICKEY = 3

    // shell:v2 packet ids (AOSP shell_protocol.h)
    const val ID_STDIN = 0
    const val ID_STDOUT = 1
    const val ID_STDERR = 2
    const val ID_EXIT = 3
    const val ID_CLOSE_STDIN = 4
    const val ID_WINDOW_SIZE = 5

    // sync: command ids (sync_service.h)
    const val ID_SYNC = 0x434e5953
    const val ID_CNXN = 0x4e584e43
    const val ID_LIST = 0x5453494c
    const val ID_SEND = 0x444e4553
    const val ID_RECV = 0x56434552
    const val ID_STAT = 0x54415453
    const val ID_DATA = 0x44415441
    const val ID_DONE = 0x454e4f44
    const val ID_FAIL = 0x4c494146
    const val ID_OKAY = 0x59414b4f

    class Message(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val data: ByteArray,
    ) {
        val dataLength: Int get() = data.size
        val tag: String
            get() = buildString {
                append((command and 0xff).toChar())
                append(((command shr 8) and 0xff).toChar())
                append(((command shr 16) and 0xff).toChar())
                append(((command shr 24) and 0xff).toChar())
            }
    }

    private val HEADER_SIZE = 24

    fun read(input: InputStream): Message? {
        val header = ByteArray(HEADER_SIZE)
        var off = 0
        while (off < HEADER_SIZE) {
            val n = input.read(header, off, HEADER_SIZE - off)
            if (n < 0) {
                if (off == 0) return null
                throw EOFException("Truncated ADB header")
            }
            off += n
        }
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val command = buffer.int
        val arg0 = buffer.int
        val arg1 = buffer.int
        val dataLength = buffer.int
        val crc = buffer.int
        val magic = buffer.int

        if (dataLength < 0 || dataLength > MAX_PAYLOAD) {
            throw IOException("Invalid ADB data length $dataLength")
        }
        if (magic != (command xor -0x1)) {
            throw IOException("Bad ADB magic 0x${magic.toString(16)} for ${command.toString(16)}")
        }
        val data = ByteArray(dataLength)
        var read = 0
        while (read < dataLength) {
            val n = input.read(data, read, dataLength - read)
            if (n < 0) throw EOFException("Truncated ADB payload")
            read += n
        }
        // Modern AOSP: crc=0 means skip check; otherwise byte-sum checksum.
        if (crc != 0 && crc != calculateChecksum(data)) {
            throw IOException("ADB Checksum mismatch on ${tag(command)}")
        }
        return Message(command, arg0, arg1, data)
    }

    fun write(output: OutputStream, command: Int, arg0: Int, arg1: Int, data: ByteArray) {
        val header = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(command)
        header.putInt(arg0)
        header.putInt(arg1)
        header.putInt(data.size)
        header.putInt(calculateChecksum(data))
        header.putInt(command xor -0x1)
        output.write(header.array())
        if (data.isNotEmpty()) output.write(data)
        output.flush()
    }

    private fun calculateChecksum(data: ByteArray): Int {
        var sum = 0
        for (b in data) {
            sum += (b.toInt() and 0xFF)
        }
        return sum
    }

    private fun tag(command: Int): String = buildString {
        append((command and 0xff).toChar())
        append(((command shr 8) and 0xff).toChar())
        append(((command shr 16) and 0xff).toChar())
        append(((command shr 24) and 0xff).toChar())
    }
}