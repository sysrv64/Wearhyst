// SPDX-License-Identifier: Apache-2.0
// Copyright (c) 2026 WearBox contributors
//
// HKDF-SHA256 and AES-128-GCM primitives used by the ADB pairing protocol
// (AOSP `pairing_auth/aes_128_gcm.cpp`), via BouncyCastle. Mirrors kadb's
// `PairingAuthCtx.android.kt` exactly so ciphertext is byte-identical.
//
// AOSP details:
//   * HKDF-SHA256 with salt = null, info = "adb pairing_auth aes-128-gcm key"
//     (27 bytes, no NUL), output 16 bytes.
//   * AES-128-GCM with a 12-byte nonce = little-endian uint64 counter followed
//     by four zero bytes; the client's encrypt and decrypt counters both start
//     at 0 (the server has its own independent counters).
//   * 16-byte authentication tag appended to the ciphertext; no AAD.

// Wearhyst adaptation of WearBox, Copyright (c) 2026 WearBox contributors (Apache-2.0).
package dev.kerneldroid.wearbox.pairing

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** HKDF-SHA256 and AES-128-GCM as specified by the ADB pairing protocol. */
internal object PairingCrypto {

    /** HKDF-SHA256; a null salt is replaced by a zero-filled block (RFC 5869). */
    fun hkdfSha256(ikm: ByteArray, info: ByteArray, length: Int, salt: ByteArray? = null): ByteArray {
        val generator = HKDFBytesGenerator(SHA256Digest())
        generator.init(HKDFParameters(ikm, salt, info))
        val out = ByteArray(length)
        generator.generateBytes(out, 0, out.size)
        return out
    }

    /** 12-byte GCM nonce: little-endian uint64 counter + four zero bytes. */
    fun nonce(counter: Long): ByteArray =
        ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(counter).array()

    /** AES-128-GCM seal; returns ciphertext with the 16-byte tag appended. */
    fun aes128GcmEncrypt(key: ByteArray, nonce: ByteArray, plaintext: ByteArray): ByteArray {
        return aes128Gcm(true, key, nonce, plaintext)
            ?: error("AES-128-GCM encryption cannot fail")
    }

    /** AES-128-GCM open; returns null if the tag does not verify. */
    fun aes128GcmDecrypt(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray): ByteArray? {
        return aes128Gcm(false, key, nonce, ciphertext)
    }

    private fun aes128Gcm(forEncryption: Boolean, key: ByteArray, nonce: ByteArray, input: ByteArray): ByteArray? {
        val spec = AEADParameters(KeyParameter(key), key.size * 8, nonce)
        val cipher = GCMBlockCipher.newInstance(AESEngine.newInstance())
        cipher.init(forEncryption, spec)
        val out = ByteArray(cipher.getOutputSize(input.size))
        val processed = cipher.processBytes(input, 0, input.size, out, 0)
        return try {
            cipher.doFinal(out, processed)
            out
        } catch (e: InvalidCipherTextException) {
            null
        }
    }
}