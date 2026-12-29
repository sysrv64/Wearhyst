// SPDX-License-Identifier: Apache-2.0
// Copyright (c) 2026 WearBox contributors
//
// SPAKE25519 oracle vectors from BoringSSL's
// `crypto/curve25519/spake25519_test.cc` harness, committed in spake2-java as
// `boringssl-spake2-vectors.json` (BoringSSL commit
// 9e04aed2d1652441d2c84e85ed21acc05e053260). Values are hardcoded here so the
// test runs without external resources and pins byte-exact compatibility.
//
// Contexts:
//   normal / high-bit-carry-2^252 / high-bit-carry-2^252-plus-5 /
//   order-minus-one / old-alice: names "alice"/"bob", password "515109".
//   aosp-adb-names: names "adb pair client\0"/"adb pair server\0", same
//   password — this is the exact ADB transcript.
//   processCases: all derived from the "normal" alice context.

package dev.kerneldroid.wearbox.pairing

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Spake25519Test {

    // ---- helpers ---------------------------------------------------------

    private fun hex(value: String): ByteArray {
        val out = ByteArray(value.length / 2)
        for (i in out.indices) {
            out[i] = value.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private fun bytes(value: String): ByteArray = value.toByteArray()

    private fun assertHex(expected: String, actual: ByteArray) {
        assertArrayEquals("expected $expected but got ${hex(actual)}", hex(expected), actual)
    }

    private fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(String.format("%02x", b.toInt() and 0xff))
        }
        return sb.toString()
    }

    // ---- exchange vectors ------------------------------------------------

    private val ALICE_PRIV_IN_NORMAL = hex(
        "0100000000000000000000000000000000000000000000000000000000000000" +
            "0000000000000000000000000000000000000000000000000000000000000000"
    )
    private val PASSWORD = hex("353135313039") // "515109"
    private val ALICE_NAME = "alice"
    private val BOB_NAME = "bob"
    private val BOB_MSG = hex("e814a51e5e1032ce32bd9e47f74fb58a42f02b61b355e062a36836dbd8de35c5")

    private fun alice(
        privateKeyInput: ByteArray = ALICE_PRIV_IN_NORMAL,
        disablePasswordScalarHack: Boolean = false,
        myName: String = ALICE_NAME,
        theirName: String = BOB_NAME,
    ): Spake25519 = Spake25519(
        role = Spake25519.Role.ALICE,
        myName = bytes(myName),
        theirName = bytes(theirName),
        privateKeyInput = privateKeyInput,
        disablePasswordScalarHack = disablePasswordScalarHack,
    )

    private fun bob(
        privateKeyInput: ByteArray,
        myName: String = BOB_NAME,
        theirName: String = ALICE_NAME,
    ): Spake25519 = Spake25519(
        role = Spake25519.Role.BOB,
        myName = bytes(myName),
        theirName = bytes(theirName),
        privateKeyInput = privateKeyInput,
    )

    // ---- exchange "normal" ------------------------------------------------

    @Test
    fun normalAliceGenerateMatchesOracle() {
        val alice = alice()
        assertHex(
            "1876811ed2c78beb885abcfeee9174e822e056d67474d7f924e5c019d087dc71",
            alice.generateMessage(PASSWORD),
        )
    }

    @Test
    fun normalAliceProcessMatchesOracle() {
        val alice = alice()
        alice.generateMessage(PASSWORD)
        assertHex(
            "f1e5cb026ca1dc0780d629cd1747b834bceed4b05417b80f2133a2bd0a0e8b21" +
                "c1467782f8cab09ba0a20c4a785029dc95c028e20deff35812c01a3a0d8e9cb2",
            alice.processMessage(BOB_MSG)!!,
        )
    }

    @Test
    fun normalBobProcessMatchesOracleAndAgreesWithAlice() {
        val bob = bob(hex(
            "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f" +
                "0000000000000000000000000000000000000000000000000000000000000000"
        ))
        val bobMsg = bob.generateMessage(PASSWORD)
        assertHex(
            "e814a51e5e1032ce32bd9e47f74fb58a42f02b61b355e062a36836dbd8de35c5",
            bobMsg,
        )
        val bobKey = bob.processMessage(
            hex("1876811ed2c78beb885abcfeee9174e822e056d67474d7f924e5c019d087dc71")
        )!!

        // Alice (the ADB client role) processes Bob's message; both keys must
        // agree with the oracle and with each other.
        val alice = alice()
        val aliceMsg = alice.generateMessage(PASSWORD)
        val aliceKey = alice.processMessage(bobMsg)!!
        assertHex(
            "f1e5cb026ca1dc0780d629cd1747b834bceed4b05417b80f2133a2bd0a0e8b21" +
                "c1467782f8cab09ba0a20c4a785029dc95c028e20deff35812c01a3a0d8e9cb2",
            aliceKey,
        )
        assertArrayEquals(aliceKey, bobKey)
    }

    // ---- exchange "high-bit-carry-2^252" ------------------------------------

    @Test
    fun highBitCarry2To252MatchesOracle() {
        // privateInput64 = 0x10 at byte 31 => privateScalar = 0x80 at byte 31,
        // exercising the cofactor shift carrying into bit 255.
        val alice = alice(hex(
            "0000000000000000000000000000000000000000000000000000000000000010" +
                "0000000000000000000000000000000000000000000000000000000000000000"
        ))
        assertHex(
            "ae3b60414ba76934aa1f268bfc23d343a0fcc004f1da1f4ab0f0cf191af6fa40",
            alice.generateMessage(PASSWORD),
        )
        assertHex(
            "94a8e9b7620d03d981cacb1fb8b75337551d07d595cc4fe427e77c3478830a89" +
                "d7832622732aa35be50b946586e0376b08ce00593cbb973c239747de688e8a97",
            alice.processMessage(BOB_MSG)!!,
        )
    }

    // ---- exchange "high-bit-carry-2^252-plus-5" --------------------------------

    @Test
    fun highBitCarry2To252Plus5MatchesOracle() {
        val alice = alice(hex(
            "0500000000000000000000000000000000000000000000000000000000000010" +
                "0000000000000000000000000000000000000000000000000000000000000000"
        ))
        assertHex(
            "fa76a5e293956ffd1e7782ead10efb67e5564de8a0ff5c8dfb1a96d9e4eee476",
            alice.generateMessage(PASSWORD),
        )
        assertHex(
            "d9397e9aa2c7ea8a681206cf7744325d91324086d92561b2e7519d32b5a1035d" +
                "8899c849c8e96b3d0348ae3798517fc33358be1333a5a219a9e90f2259c8f3bc",
            alice.processMessage(BOB_MSG)!!,
        )
    }

    // ---- exchange "order-minus-one" --------------------------------------------

    @Test
    fun orderMinusOneMatchesOracle() {
        // privateInput64 = l - 1: after sc_reduce and left_shift_3 the scalar
        // is 8l - 8, whose bit 255 is set (top byte 0x80).
        val alice = alice(hex(
            "ecd3f55c1a631258d69cf7a2def9de1400000000000000000000000000000010" +
                "0000000000000000000000000000000000000000000000000000000000000000"
        ))
        assertHex(
            "58e879f7c7c7dee563d11a0764f8e323dd0c2f46799b69de637409343c9094c5",
            alice.generateMessage(PASSWORD),
        )
        assertHex(
            "4cda88ce6753f4dc818b81411b8b12400ac6d038deb1b18c96c4b6e20da80e7b" +
                "2ceae5eba89db3b9b3de52d9222e2d1fb0049b4c474c3d55d5e2fc9f40666419",
            alice.processMessage(BOB_MSG)!!,
        )
    }

    // ---- exchange "old-alice" (password-scalar hack disabled) ------------------

    @Test
    fun oldAliceDisablesPasswordScalarHack() {
        // With the "normal" password the reduced scalar already has low bits 0,
        // so the hardening is a no-op and outputs match exchange "normal".
        val alice = alice(disablePasswordScalarHack = true)
        assertHex(
            "1876811ed2c78beb885abcfeee9174e822e056d67474d7f924e5c019d087dc71",
            alice.generateMessage(PASSWORD),
        )
        assertHex(
            "f1e5cb026ca1dc0780d629cd1747b834bceed4b05417b80f2133a2bd0a0e8b21" +
                "c1467782f8cab09ba0a20c4a785029dc95c028e20deff35812c01a3a0d8e9cb2",
            alice.processMessage(BOB_MSG)!!,
        )
    }

    // ---- exchange "aosp-adb-names" (the real ADB transcript) --------------------

    @Test
    fun aospAdbNamesMatchesOracle() {
        val alice = alice(
            myName = "adb pair client\u0000",
            theirName = "adb pair server\u0000",
        )
        assertHex(
            "1876811ed2c78beb885abcfeee9174e822e056d67474d7f924e5c019d087dc71",
            alice.generateMessage(PASSWORD),
        )
        assertHex(
            "5c1a3ba6d4176e4f1cce1b33d22d10ea5c94078c35d6adde6b01365f0df35d1f" +
                "50b7a5ad6910bfc17295e5d1969e502a6141cdc5c7e2cc99b238d786c9275865",
            alice.processMessage(BOB_MSG)!!,
        )
    }

    // ---- processCases (all on the "normal" alice context) ------------------------

    @Test
    fun invalidLengthMessageFails() {
        val alice = alice()
        alice.generateMessage(PASSWORD)
        assertNull(alice.processMessage(ByteArray(31)))
        assertNull(alice.processMessage(ByteArray(33)))
    }

    @Test
    fun invalidEncodingAllFfIsAcceptedLikeBoringSsl() {
        // BoringSSL accepts non-canonical encodings: y = 2^255 - 1 wraps mod p
        // to 18 and the point happens to be on the curve.
        val alice = alice()
        alice.generateMessage(PASSWORD)
        assertHex(
            "bddf615441437c1a4066c69a5c618fa60d4eec7de489f203ec858996fed6f7c1" +
                "66b97c1fa09430a27e7a42c47a24d96ff340245e64485105575bb6fca32d516d",
            alice.processMessage(hex("ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff"))!!,
        )
    }

    @Test
    fun corruptedValidMessageBit0IsAcceptedLikeBoringSsl() {
        // Flipping bit 0 of Bob's valid message yields another on-curve point.
        val alice = alice()
        alice.generateMessage(PASSWORD)
        assertHex(
            "4d95fff14ff133c85b657ed3f5c2d8f296223ab9e007f7f3e53b77f018dda8fd" +
                "b7643234ce36811c275473a8a7cb9606635d436497bd57367e6fecc3256d578e",
            alice.processMessage(hex("e914a51e5e1032ce32bd9e47f74fb58a42f02b61b355e062a36836dbd8de35c5"))!!,
        )
    }

    @Test
    fun identityAfterUnmaskingIsAcceptedLikeAosp() {
        // After unmasking with w*N the peer point is the identity; AOSP does
        // not reject this, and the derived key is pinned below.
        val alice = alice()
        alice.generateMessage(PASSWORD)
        assertHex(
            "7429af78efc5b3d678ab2888a64786e708f13220c98f824b53132961e287be6a" +
                "4c7249e9d622b3d4190b6d39961c12a6767bdb9ab11042cfe4aa58dc7071f7b1",
            alice.processMessage(hex("b913bb9caea8f58dade78801fd10ca3e350ed15d670f2d4b1efc34d2acf57256"))!!,
        )
    }

    // ---- lifecycle ---------------------------------------------------------------

    @Test
    fun generateMessageMayOnlyBeCalledOnce() {
        val alice = alice()
        alice.generateMessage(PASSWORD)
        try {
            alice.generateMessage(PASSWORD)
            throw AssertionError("second generateMessage must fail")
        } catch (expected: IllegalStateException) {
        }
    }

    @Test
    fun processMessageRequiresGenerateMessage() {
        val alice = alice()
        try {
            alice.processMessage(BOB_MSG)
            throw AssertionError("processMessage before generateMessage must fail")
        } catch (expected: IllegalStateException) {
        }
    }

    @Test
    fun destroyedContextRejectsUse() {
        val alice = alice()
        alice.generateMessage(PASSWORD)
        alice.destroy()
        try {
            alice.generateMessage(PASSWORD)
            throw AssertionError("generateMessage after destroy must fail")
        } catch (expected: IllegalStateException) {
        }
    }
}