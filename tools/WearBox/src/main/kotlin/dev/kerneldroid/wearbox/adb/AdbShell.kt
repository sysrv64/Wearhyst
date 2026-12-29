// Wearhyst adaptation of WearBox, Copyright (c) 2026 WearBox contributors (Apache-2.0).
package dev.kerneldroid.wearbox.adb

import android.util.Log
import java.io.IOException

private const val TAG = "WearBox-Shell"

data class ShellResult(
    val output: String,
    val errorOutput: String,
    val exitCode: Int,
) {
    val succeeded: Boolean get() = exitCode == 0
}

class AdbShell(private val connection: AdbConnection) {

    /**
     * Runs a single command via the `shell,v2,raw:` service and waits for the
     * channel to close. The v2 protocol multiplexes stdout/stderr/exit-code
     * packets over a single channel, giving us the real process exit code.
     *
     * [readTimeoutMillis] is the maximum time to wait for the *next* packet
     * or the close signal. A command that is still running but quiet (e.g.
     * `pm install`) must not be aborted prematurely.
     */
    fun shell(command: String, readTimeoutMillis: Long = 5000): ShellResult {
        Log.d(TAG, "Running shell command: $command")
        val channel = connection.openChannel("shell,v2,raw:$command")
        if (!channel.awaitOpen(5000)) {
            channel.closeChannel()
            throw IOException("Device rejected shell channel for: $command")
        }

        val parser = ShellV2Parser()
        try {
            while (parser.exitCode < 0) {
                val message = channel.receive(readTimeoutMillis) ?: break
                parser.feed(message.data)
            }
            return parser.result()
        } finally {
            channel.closeChannel()
        }
    }

    fun open(command: String): AdbConnection.Channel {
        val channel = connection.openChannel("shell:$command")
        if (!channel.awaitOpen(5000)) {
            channel.closeChannel()
            throw IOException("Device rejected shell channel")
        }
        return channel
    }

    fun writeStdin(channel: AdbConnection.Channel, data: ByteArray) {
        channel.write(data)
    }

    fun closeStdin(channel: AdbConnection.Channel) {
        channel.closeChannel()
    }
}
