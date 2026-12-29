// SPDX-License-Identifier: Apache-2.0
// Copyright (c) 2026 WearBox contributors
//
// ADB pairing wire framing (AOSP `pairing_connection/pairing_connection.cpp`).
// Note: despite `pairing.proto` defining the `PairingPacket.Type` enum, the
// packets are NOT protobuf-encoded — the framing is a fixed 6-byte header:
//
//   uint8 version (1)
//   uint8 type    (0 = SPAKE2_MSG, 1 = PEER_INFO)
//   uint32 payload_size (big-endian)
//
// followed by the raw payload. PeerInfo is exactly 8192 bytes: one type byte
// plus 8191 data bytes (zero-padded).

// Wearhyst adaptation of WearBox, Copyright (c) 2026 WearBox contributors (Apache-2.0).
package dev.kerneldroid.wearbox.pairing

import java.nio.ByteBuffer

/** ADB pairing packet framing and PeerInfo encoding. */
internal object PairingPacket {

    const val HEADER_SIZE = 6
    const val CURRENT_HEADER_VERSION: Byte = 1
    const val MIN_HEADER_VERSION: Byte = 1
    const val MAX_HEADER_VERSION: Byte = 1

    /** kMaxPayloadSize = 2 * kMaxPeerInfoSize = 16384. */
    const val MAX_PAYLOAD_SIZE = 2 * PeerInfo.MAX_PEER_INFO_SIZE

    const val SPAKE2_MSG: Byte = 0
    const val PEER_INFO: Byte = 1

    /** 6-byte network header, big-endian payload size. */
    class Header(val version: Byte, val type: Byte, val payloadSize: Int) {
        fun writeTo(buffer: ByteBuffer) {
            buffer.put(version).put(type).putInt(payloadSize)
        }

        companion object {
            /** Returns null for unsupported version/type or out-of-range payload. */
            fun readFrom(buffer: ByteBuffer): Header? {
                val version = buffer.get()
                val type = buffer.get()
                val payloadSize = buffer.getInt()
                if (version < MIN_HEADER_VERSION || version > MAX_HEADER_VERSION) return null
                if (type != SPAKE2_MSG && type != PEER_INFO) return null
                if (payloadSize <= 0 || payloadSize > MAX_PAYLOAD_SIZE) return null
                return Header(version, type, payloadSize)
            }
        }
    }

    /** 8192-byte PeerInfo: one type byte + 8191 data bytes. */
    class PeerInfo(val type: Byte, dataInput: ByteArray) {
        private val data = ByteArray(MAX_PEER_INFO_SIZE - 1)

        init {
            System.arraycopy(dataInput, 0, this.data, 0, minOf(dataInput.size, MAX_PEER_INFO_SIZE - 1))
        }

        val dataBytes: ByteArray
            get() = data

        fun writeTo(buffer: ByteBuffer) {
            buffer.put(type).put(data)
        }

        companion object {
            /** kMaxPeerInfoSize = 8192 (AOSP pairing_connection.h). */
            const val MAX_PEER_INFO_SIZE = 1 shl 13

            /** Client -> server: base64(Android RSA public key struct) + " " + name + NUL. */
            const val ADB_RSA_PUB_KEY: Byte = 0

            /** Server -> client: the pairing device GUID. */
            const val ADB_DEVICE_GUID: Byte = 1

            fun readFrom(buffer: ByteBuffer): PeerInfo {
                val type = buffer.get()
                val data = ByteArray(MAX_PEER_INFO_SIZE - 1)
                buffer.get(data)
                return PeerInfo(type, data)
            }
        }
    }
}