// SPDX-License-Identifier: Apache-2.0
// Copyright (c) 2026 WearBox contributors
//
// SPAKE25519 as used by AOSP adb pairing (BoringSSL `spake25519.cc`):
//
//   generate: P* = x*B + w*<M|N>, where x = sc_reduce(rand64)*8 (all 256 bits
//             used) and w = hardened(sc_reduce(SHA-512(password))).
//   process:  Q = Q* - w*<N|M>, dh = x*Q, then a SHA-512 transcript of the
//             length-prefixed (8-byte LE) fields: my_name, their_name, my_msg,
//             their_msg, encode(dh), SHA-512(password) -> 64-byte key.
//
// The password-scalar hardening adds l/2l/4l based on the low three bits of the
// evolving scalar — the "copy-paste error" workaround BoringSSL ships so that
// the mask is always in the prime-order subgroup.
//
// Interop notes:
//   * Non-canonical point encodings wrap mod p instead of failing (BoringSSL
//     `ge_frombytes_vartime` semantics; the all-0xff oracle vector passes).
//   * An identity point after unmasking is NOT rejected (AOSP compatibility).
//   * `processMessage` returns null only for wrong length or off-curve points.

// Wearhyst adaptation of WearBox, Copyright (c) 2026 WearBox contributors (Apache-2.0).
package dev.kerneldroid.wearbox.pairing

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Arrays
import javax.security.auth.Destroyable

/**
 * SPAKE25519 context bound to one protocol role.
 *
 * For adb pairing the client is ALICE (`adb pair client\0`) and the server is
 * BOB (`adb pair server\0`).
 */
class Spake25519(
    private val role: Role,
    private val myName: ByteArray,
    private val theirName: ByteArray,
    private val privateKeyInput: ByteArray? = null,
    private val disablePasswordScalarHack: Boolean = false,
) : Destroyable {

    enum class Role { ALICE, BOB }

    companion object {
        const val MSG_SIZE = 32
        const val KEY_SIZE = 64
    }

    private val privateScalar: java.math.BigInteger = run {
        val input = privateKeyInput ?: ByteArray(64).also { SecureRandom().nextBytes(it) }
        require(input.size == 64) { "SPAKE25519 private key input must be 64 bytes" }
        // sc_reduce then multiply by the cofactor eight; the shift may set bit
        // 255, which Ed25519.scalarMult processes.
        Ed25519.scReduce(input).shiftLeft(3)
    }

    private var passwordScalar: java.math.BigInteger? = null
    private var passwordHash: ByteArray? = null
    private var myMsg: ByteArray? = null
    private var key: ByteArray? = null
    private var destroyed = false

    /**
     * Generates this side's 32-byte SPAKE25519 message from the shared password
     * (the pairing code concatenated with the TLS exported keying material).
     * May only be called once per instance.
     */
    fun generateMessage(password: ByteArray): ByteArray {
        check(!destroyed) { "context is destroyed" }
        check(myMsg == null) { "generateMessage may only be called once" }

        val pwdHash = Ed25519.sha512(password)
        var pwScalar = Ed25519.scReduce(pwdHash)
        if (!disablePasswordScalarHack) {
            var order = Ed25519.L
            if (pwScalar.testBit(0)) pwScalar = pwScalar.add(order)
            order = order.shiftLeft(1)
            if (pwScalar.testBit(1)) pwScalar = pwScalar.add(order)
            order = order.shiftLeft(1)
            if (pwScalar.testBit(2)) pwScalar = pwScalar.add(order)
        }
        passwordScalar = pwScalar
        passwordHash = pwdHash

        val maskPoint = if (role == Role.ALICE) Ed25519.M else Ed25519.N
        val base = Ed25519.scalarMultBase(privateScalar)
        val mask = Ed25519.scalarMult(maskPoint, pwScalar)
        val msg = Ed25519.encodePoint(Ed25519.add(base, mask))
        myMsg = msg
        return msg
    }

    /**
     * Processes the peer's 32-byte message and derives the 64-byte shared key.
     * Returns null if the message has the wrong length or decodes to a point
     * that is not on the curve. Must follow [generateMessage].
     */
    fun processMessage(theirMsg: ByteArray): ByteArray? {
        check(!destroyed) { "context is destroyed" }
        val pwScalar = passwordScalar
            ?: throw IllegalStateException("generateMessage must be called before processMessage")
        val myMsg = myMsg
            ?: throw IllegalStateException("generateMessage must be called before processMessage")
        if (theirMsg.size != MSG_SIZE) return null

        val qStar = Ed25519.decodePoint(theirMsg) ?: return null

        // Unmask the peer's value: Q = Q* - w*<N|M>.
        val peerMaskPoint = if (role == Role.ALICE) Ed25519.N else Ed25519.M
        val peerMask = Ed25519.scalarMult(peerMaskPoint, pwScalar)
        val q = Ed25519.sub(qStar, peerMask)

        // dh = x*Q
        val dh = Ed25519.scalarMult(q, privateScalar)
        val dhEncoded = Ed25519.encodePoint(dh)

        // Transcript (BoringSSL update_with_length_prefix): 8-byte LE length
        // prefix, then the field, for each of the six fields.
        val sha = MessageDigest.getInstance("SHA-512")
        val transcript = ByteArrayOutputStream()
        if (role == Role.ALICE) {
            updateWithLengthPrefix(transcript, myName)
            updateWithLengthPrefix(transcript, theirName)
            updateWithLengthPrefix(transcript, myMsg)
            updateWithLengthPrefix(transcript, theirMsg)
        } else {
            updateWithLengthPrefix(transcript, theirName)
            updateWithLengthPrefix(transcript, myName)
            updateWithLengthPrefix(transcript, theirMsg)
            updateWithLengthPrefix(transcript, myMsg)
        }
        updateWithLengthPrefix(transcript, dhEncoded)
        updateWithLengthPrefix(transcript, passwordHash!!)

        val derived = sha.digest(transcript.toByteArray())
        key = derived
        return derived
    }

    private fun updateWithLengthPrefix(out: ByteArrayOutputStream, data: ByteArray) {
        val length = data.size.toLong()
        for (i in 0 until 8) {
            out.write(((length ushr (8 * i)) and 0xff).toInt())
        }
        out.write(data)
    }

    override fun destroy() {
        destroyed = true
        passwordHash?.let { Arrays.fill(it, 0) }
        key?.let { Arrays.fill(it, 0) }
        passwordHash = null
        passwordScalar = null
        myMsg = null
        key = null
    }

    override fun isDestroyed(): Boolean = destroyed
}