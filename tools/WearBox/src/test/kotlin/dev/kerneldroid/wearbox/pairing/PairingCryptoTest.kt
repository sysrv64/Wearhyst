// SPDX-License-Identifier: Apache-2.0
// Copyright (c) 2026 WearBox contributors
//
// KATs for the ADB pairing crypto chain:
//   * RFC 5869 HKDF-SHA256 test vectors A.1 and A.2.
//   * The ADB-specific chain: HKDF-SHA256(SPAKE25519 key from the
//     "aosp-adb-names" oracle exchange, info "adb pairing_auth aes-128-gcm key",
//     salt = null) -> 16-byte AES key, then AES-128-GCM with the LE-counter
//     nonce. Expected values were independently computed with Python
//     (cryptography/hazmat) against the AOSP aes_128_gcm.cpp parameters.

package dev.kerneldroid.wearbox.pairing

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PairingCryptoTest {

    private fun hex(value: String): ByteArray {
        val out = ByteArray(value.length / 2)
        for (i in out.indices) {
            out[i] = value.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private fun assertHex(expected: String, actual: ByteArray) {
        assertArrayEquals(expected, hex(expected), actual)
    }

    // ---- HKDF-SHA256 (RFC 5869) -------------------------------------------

    @Test
    fun hkdfRfc5869TestCase1() {
        // IKM = 0x0b*22, salt = 0x00..0x0c, info = 0xf0..0xf9, L = 42.
        val okm = PairingCrypto.hkdfSha256(
            ikm = ByteArray(22) { 0x0b },
            salt = ByteArray(13) { it.toByte() },
            info = ByteArray(10) { (0xf0 + it).toByte() },
            length = 42,
        )
        assertHex(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf" +
                "34007208d5b887185865",
            okm,
        )
    }

    @Test
    fun hkdfRfc5869TestCase2() {
        // IKM = 0x00..0x4f, salt = 0x60..0x6f, info = 0xb0..0xc2, L = 82.
        val okm = PairingCrypto.hkdfSha256(
            ikm = ByteArray(80) { it.toByte() },
            salt = ByteArray(16) { (0x60 + it).toByte() },
            info = ByteArray(19) { (0xb0 + it).toByte() },
            length = 82,
        )
        assertHex(
            "c4c29dc43d5364fe9498a247b80c7466724387be3e22a33458906712a93007a6" +
                "a64e6e842ee50196f523f9fefa5f49fd58138d7a5906ed11a58608b35be6fae8" +
                "7cacd50cc9bba6da5c5ac18ef4c844c011e8",
            okm,
        )
    }

    // ---- ADB chain ---------------------------------------------------------

    private val AOSP_ADB_NAMES_SPAKE2_KEY = hex(
        "5c1a3ba6d4176e4f1cce1b33d22d10ea5c94078c35d6adde6b01365f0df35d1f" +
            "50b7a5ad6910bfc17295e5d1969e502a6141cdc5c7e2cc99b238d786c9275865"
    )

    @Test
    fun adbHkdfDerivesExpectedAesKey() {
        val key = PairingCrypto.hkdfSha256(
            ikm = AOSP_ADB_NAMES_SPAKE2_KEY,
            info = "adb pairing_auth aes-128-gcm key".toByteArray(Charsets.UTF_8),
            length = 16,
        )
        assertHex("199c95423c9ff5995894e962659838c7", key)
    }

    @Test
    fun aesGcmCounterNoncesMatchAosp() {
        val key = PairingCrypto.hkdfSha256(
            ikm = AOSP_ADB_NAMES_SPAKE2_KEY,
            info = "adb pairing_auth aes-128-gcm key".toByteArray(Charsets.UTF_8),
            length = 16,
        )
        val plaintext = ByteArray(1024) { (it % 256).toByte() }

        val encrypted0 = PairingCrypto.aes128GcmEncrypt(key, PairingCrypto.nonce(0), plaintext)
        assertHex(
            "114f138eed74869a36ea3bde7d101fa8",
            encrypted0.copyOfRange(0, 16),
        )
        assertHex(
            "f0fbc07adc8861db713c2e8bc3563cc8",
            encrypted0.copyOfRange(encrypted0.size - 16, encrypted0.size),
        )

        val encrypted1 = PairingCrypto.aes128GcmEncrypt(key, PairingCrypto.nonce(1), plaintext)
        assertHex(
            "d5336f30798e8e509f460192068a7bc5",
            encrypted1.copyOfRange(0, 16),
        )

        // Decrypt round-trips and rejects a wrong nonce.
        assertArrayEquals(plaintext, PairingCrypto.aes128GcmDecrypt(key, PairingCrypto.nonce(0), encrypted0))
        assertNull(PairingCrypto.aes128GcmDecrypt(key, PairingCrypto.nonce(1), encrypted0))
        assertNull(PairingCrypto.aes128GcmDecrypt(key, PairingCrypto.nonce(0), encrypted1))
    }

    @Test
    fun aesGcmRejectsTamperedCiphertext() {
        val key = ByteArray(16) { (it + 1).toByte() }
        val plaintext = "hello adb pairing".toByteArray(Charsets.UTF_8)
        val encrypted = PairingCrypto.aes128GcmEncrypt(key, PairingCrypto.nonce(0), plaintext)
        encrypted[5] = (encrypted[5].toInt() xor 0x01).toByte()
        assertNull(PairingCrypto.aes128GcmDecrypt(key, PairingCrypto.nonce(0), encrypted))
    }

    @Test
    fun nonceLayoutMatchesAosp() {
        // 12 bytes: LE uint64 counter + 4 zero bytes.
        assertHex("000000000000000000000000", PairingCrypto.nonce(0))
        assertHex("010000000000000000000000", PairingCrypto.nonce(1))
        assertHex("ffffffffffffffff00000000", PairingCrypto.nonce(-1))
    }
}