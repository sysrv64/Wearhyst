// SPDX-License-Identifier: Apache-2.0
// Copyright (c) 2026 WearBox contributors
//
// Hand-rolled Edwards25519 field/group arithmetic (immutable BigInteger).
//
// Why not BouncyCastle? BC's `org.bouncycastle.math.ec.rfc7748.X25519` computes
// Montgomery u-coordinates only; the compressed-Edwards encoding used by
// SPAKE25519 carries the sign bit of x in the top bit of y, which cannot be
// recovered from u. BC's `org.bouncycastle.math.ec.rfc8032.Ed25519` (1.84) does
// not expose scalarMultBase/scalarMult/decodePoint/encodePoint publicly
// (verified against bcprov-jdk18on-1.84 via javap). The arithmetic here is a
// straightforward BigInteger port of the reference algorithm, byte-verified
// against BoringSSL's `crypto/curve25519/spake25519.cc` oracle vectors.
//
// Protocol reference: BoringSSL `crypto/curve25519/spake25519.cc` (used by AOSP
// `packages/modules/adb` pairing_auth). All scalars are little-endian 32-byte
// values; the SPAKE25519 private scalar is used with all 256 bits (after
// left_shift_3, bit 255 may be set and must be processed).

// Wearhyst adaptation of WearBox, Copyright (c) 2026 WearBox contributors (Apache-2.0).
package dev.kerneldroid.wearbox.pairing

import java.math.BigInteger
import java.security.MessageDigest

/** Edwards25519 prime field and group arithmetic, mirroring BoringSSL spake25519. */
internal object Ed25519 {

    /** Field prime p = 2^255 - 19. */
    val P: BigInteger = BigInteger("7fffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffed", 16)

    /** Group order l = 2^252 + 27742317777372353535851937790883648493. */
    val L: BigInteger = BigInteger("1000000000000000000000000000000014def9dea2f79cd65812631a5cf5d3ed", 16)

    private val TWO: BigInteger = BigInteger.valueOf(2)

    /** d = -121665 / 121666 mod p (Edwards curve constant). */
    private val D: BigInteger = BigInteger.valueOf(-121665)
        .multiply(BigInteger.valueOf(121666).modInverse(P))
        .mod(P)

    /** sqrt(-1) mod p = 2^((p-1)/4) mod p, used by point decompression (p = 5 mod 8). */
    private val SQRT_M1: BigInteger = TWO.modPow(P.subtract(BigInteger.ONE).divide(BigInteger.valueOf(4)), P)

    /** Extended homogeneous coordinates: x = X/Z, y = Y/Z, T = X*Y/Z (all mod p). */
    data class Point(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger) {
        init {
            require(x.signum() >= 0 && y.signum() >= 0 && z.signum() >= 0 && t.signum() >= 0)
        }
    }

    /** Identity element (0, 1). */
    val IDENTITY = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)

    /** Standard Ed25519 base point, decoded from its canonical encoding. */
    val BASE: Point = decodePoint(
        hexBytes("5866666666666666666666666666666666666666666666666666666666666666")
    )!!

    /** SPAKE25519 generator M (BoringSSL spake25519.cc). */
    val M: Point = decodePoint(
        hexBytes("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e")
    )!!

    /** SPAKE25519 generator N (BoringSSL spake25519.cc). */
    val N: Point = decodePoint(
        hexBytes("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778")
    )!!

    private fun mod(value: BigInteger): BigInteger {
        val r = value.mod(P)
        return if (r.signum() < 0) r.add(P) else r
    }

    /**
     * Decodes a 32-byte compressed Edwards point.
     *
     * Semantics match BoringSSL `x25519_ge_frombytes_vartime`: the top bit is
     * the sign of x, y is reduced mod p (non-canonical encodings wrap instead
     * of being rejected — the all-0xff oracle vector relies on this), and
     * x^2 = (y^2-1) / (d*y^2+1). Returns null if no point exists.
     */
    fun decodePoint(encoded: ByteArray): Point? {
        if (encoded.size != 32) return null
        val yBytes = encoded.copyOf()
        val sign = (yBytes[31].toInt() and 0x80) != 0
        yBytes[31] = (yBytes[31].toInt() and 0x7f).toByte()
        val y = BigInteger(1, yBytes.reversedArray()).mod(P)

        // x^2 = (y^2 - 1) / (d*y^2 + 1) mod p
        val ySquared = y.multiply(y).mod(P)
        val numerator = mod(ySquared.subtract(BigInteger.ONE))
        val denominator = mod(D.multiply(ySquared).add(BigInteger.ONE))
        if (denominator.signum() == 0) return null // implies a non-existent square
        var x = numerator.multiply(denominator.modInverse(P)).mod(P)

        // sqrt(x^2) with the p = 5 (mod 8) shortcut; multiply by sqrt(-1) on the
        // non-residue branch, exactly like BoringSSL/ref10's invsqrt handling.
        val target = numerator.multiply(denominator.modInverse(P)).mod(P)
        x = x.modPow(P.add(BigInteger.valueOf(3)).divide(BigInteger.valueOf(8)), P)
        if (!x.multiply(x).mod(P).equals(target)) {
            x = x.multiply(SQRT_M1).mod(P)
            if (!x.multiply(x).mod(P).equals(target)) {
                return null
            }
        }
        if (x.testBit(0) != sign) {
            // ref10: negate; negating zero keeps it zero (P - 0 == 0 mod p).
            x = mod(x.negate())
        }
        val z = BigInteger.ONE
        return Point(x, y, z, mod(x.multiply(y)))
    }

    /** Encodes a point as 32 bytes: little-endian y with the top bit = x mod 2. */
    fun encodePoint(point: Point): ByteArray {
        val zInv = point.z.modInverse(P)
        val y = point.y.multiply(zInv).mod(P)
        val x = point.x.multiply(zInv).mod(P)
        val out = leBytes(y)
        if (x.testBit(0)) {
            out[31] = (out[31].toInt() or 0x80).toByte()
        }
        return out
    }

    /** Complete (unified) Edwards addition; correct for all inputs, incl. identity. */
    fun add(p1: Point, p2: Point): Point {
        val a = mod((p1.y.subtract(p1.x)).multiply(p2.y.subtract(p2.x)))
        val b = mod((p1.y.add(p1.x)).multiply(p2.y.add(p2.x)))
        val c = mod(p1.t.multiply(TWO).multiply(D).multiply(p2.t))
        val d = mod(p1.z.multiply(TWO).multiply(p2.z))
        val e = mod(b.subtract(a))
        val f = mod(d.subtract(c))
        val g = mod(d.add(c))
        val h = mod(b.add(a))
        return Point(
            mod(e.multiply(f)),
            mod(g.multiply(h)),
            mod(f.multiply(g)),
            mod(e.multiply(h)),
        )
    }

    /** Point negation. */
    fun negate(point: Point): Point = Point(
        mod(point.x.negate()),
        point.y,
        point.z,
        mod(point.t.negate()),
    )

    /** p1 - p2 = p1 + (-p2). */
    fun sub(p1: Point, p2: Point): Point = add(p1, negate(p2))

    /** Point doubling (RFC 8032 5.1.4). */
    fun double(point: Point): Point {
        val a = mod(point.x.multiply(point.x))
        val b = mod(point.y.multiply(point.y))
        val c = mod(TWO.multiply(point.z).multiply(point.z))
        val h = mod(a.add(b))
        val e = mod(h.subtract(point.x.add(point.y).multiply(point.x.add(point.y))))
        val g = mod(a.subtract(b))
        val f = mod(c.add(g))
        return Point(
            mod(e.multiply(f)),
            mod(g.multiply(h)),
            mod(f.multiply(g)),
            mod(e.multiply(h)),
        )
    }

    /**
     * Scalar multiplication over all 256 bits of `scalar` (LSB-first
     * double-and-add). SPAKE25519 scalars may have bit 255 set after the
     * cofactor left-shift, so all bits are processed — matching BoringSSL's
     * `x25519_ge_scalarmult`.
     */
    fun scalarMult(point: Point, scalar: BigInteger): Point {
        var result = IDENTITY
        var base = point
        var s = scalar
        for (i in 0 until 256) {
            if (s.testBit(0)) {
                result = add(result, base)
            }
            base = double(base)
            s = s.shiftRight(1)
        }
        return result
    }

    /** Scalar multiplication by the base point. */
    fun scalarMultBase(scalar: BigInteger): Point = scalarMult(BASE, scalar)

    /** Reduces a 64-byte little-endian input modulo the group order l. */
    fun scReduce(input: ByteArray): BigInteger {
        require(input.size == 64)
        val value = BigInteger(1, input.reversedArray())
        return value.mod(L)
    }

    /** SHA-512. */
    fun sha512(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(data)

    /** Little-endian 32-byte encoding of a non-negative value. */
    fun leBytes(value: BigInteger): ByteArray {
        val be = value.toByteArray()
        var start = 0
        if (be.size > 1 && be[0] == 0.toByte()) {
            start = 1 // strip the sign byte
        }
        val out = ByteArray(32)
        for (i in 0 until be.size - start) {
            out[i] = be[be.size - 1 - i]
        }
        return out
    }

    private fun hexBytes(hex: String): ByteArray {
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}
