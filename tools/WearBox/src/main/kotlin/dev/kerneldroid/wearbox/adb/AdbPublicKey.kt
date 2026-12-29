// SPDX-License-Identifier: Apache-2.0
// Copyright (c) 2026 WearBox contributors
//
// Encodes an RSAPublicKey into the custom Android binary format adbd expects
// (system/core/libcrypto_utils/android_pubkey.c):
//
//   struct RSAPublicKey {                 // little-endian, 524 bytes total
//     uint32_t modulus_size_words;        // 64
//     uint32_t n0inv;                     // -N[0]^-1 mod 2^32
//     uint8_t  modulus[256];              // little-endian
//     uint8_t  rr[256];                   // (2^(rsa_size))^2 mod N, LE
//     uint32_t exponent;                  // little-endian
//   };
//
// Used in two places with the same encoding:
//   * AUTH RSAPUBLICKEY payloads — base64(encoded) + " " + name + NUL
//     (adb_auth.cpp, send_auth_response).
//   * Pairing PeerInfo payloads — base64(encoded) + " " + name + NUL, padded
//     to 700 + name.length + 2 bytes (pairing_connection, peer_info.h).

// Wearhyst adaptation of WearBox, Copyright (c) 2026 WearBox contributors (Apache-2.0).
package dev.kerneldroid.wearbox.adb

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.InvalidKeyException
import java.security.interfaces.RSAPublicKey

/** Android ADB RSA public-key encoding. */
object AdbPublicKey {

    private const val MODULUS_SIZE_BYTES = 2048 / 8 // 256
    private const val MODULUS_SIZE_WORDS = MODULUS_SIZE_BYTES / 4 // 64
    private const val ENCODED_SIZE = 3 * 4 + 2 * MODULUS_SIZE_BYTES // 524
    private const val BASE64_LINE_LENGTH = 4 * ((ENCODED_SIZE + 2) / 3) // 700

    private val TWO: BigInteger = BigInteger.valueOf(2)

    /** base64(encode(key)) + " " + name + NUL — the AUTH RSAPUBLICKEY payload. */
    @OptIn(ExperimentalEncodingApi::class)
    fun encodeAuthPayload(publicKey: RSAPublicKey, name: String): ByteArray {
        val base64 = Base64.encode(encode(publicKey))
        return (base64 + " $name\u0000").toByteArray(Charsets.UTF_8)
    }

    /**
     * base64(encode(key)) + " " + name + NUL, in a buffer of exactly
     * (700 + name.length + 2) bytes — the client half of the PeerInfo payload.
     */
    @OptIn(ExperimentalEncodingApi::class)
    fun encodePeerInfoPayload(publicKey: RSAPublicKey, name: String): ByteArray {
        val encoded = encode(publicKey)
        val base64 = Base64.encode(encoded).toByteArray(Charsets.UTF_8)
        val userInfo = " $name\u0000".toByteArray(Charsets.UTF_8)
        val out = ByteArray(BASE64_LINE_LENGTH + userInfo.size)
        System.arraycopy(base64, 0, out, 0, base64.size)
        System.arraycopy(userInfo, 0, out, BASE64_LINE_LENGTH, userInfo.size)
        return out
    }

    /** Encodes the key in the Android RSA public key binary format (524 bytes). */
    fun encode(publicKey: RSAPublicKey): ByteArray {
        val modulus = publicKey.modulus
        if (modulus.bitLength() != MODULUS_SIZE_BYTES*8 || !modulus.testBit(0)) {
            throw InvalidKeyException("Invalid key length " + modulus.toByteArray().size)
        }
        val keyStruct = ByteBuffer.allocate(ENCODED_SIZE).order(ByteOrder.LITTLE_ENDIAN)

        // modulus_size_words
        keyStruct.putInt(MODULUS_SIZE_WORDS)

        // n0inv = -1 / N[0] mod 2^32
        val r32 = BigInteger.ONE.shiftLeft(32)
        var n0inv = modulus.mod(r32).modInverse(r32)
        n0inv = r32.subtract(n0inv)
        keyStruct.putInt(n0inv.toInt())

        // modulus, little-endian, zero-padded to 256 bytes
        keyStruct.put(beToLePadded(MODULUS_SIZE_BYTES, modulus))

        // rr = (2^(rsa_size))^2 mod N
        val rr = TWO.modPow(BigInteger.valueOf(MODULUS_SIZE_BYTES.toLong() * 16), modulus)
        keyStruct.put(beToLePadded(MODULUS_SIZE_BYTES, rr))

        // exponent
        require(publicKey.publicExponent.signum() > 0 && publicKey.publicExponent.bitLength() <= 32)
        keyStruct.putInt(publicKey.publicExponent.toInt())

        return keyStruct.array()
    }

    /** Big-endian BigInteger bytes -> little-endian, zero-padded/truncated to `len`. */
    private fun beToLePadded(len: Int, value: BigInteger): ByteArray {
        val be = value.toByteArray()
        var start = 0
        if (be.size > 1 && be[0] == 0.toByte()) {
            start = 1 // strip the sign byte
        }
        val out = ByteArray(len)
        val count = minOf(be.size - start, len)
        for (i in 0 until count) {
            out[i] = be[be.size - 1 - i]
        }
        return out
    }
}