// SPDX-License-Identifier: Apache-2.0
package dev.kerneldroid.wearbox.adb

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import org.junit.Assert.*
import org.junit.Test

class AdbPublicKeyFormatTest {
    @Test fun montgomeryParameterIsRSquaredNotR() {
        val key=KeyPairGenerator.getInstance("RSA").apply{initialize(2048)}.generateKeyPair().public as RSAPublicKey
        val packed=ByteBuffer.wrap(AdbPublicKey.encode(key)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(64,packed.int)
        val n0inv=BigInteger.valueOf(packed.int.toLong() and 0xffffffffL)
        val nBytes=ByteArray(256).also(packed::get)
        val rrBytes=ByteArray(256).also(packed::get)
        val n=BigInteger(1,nBytes.reversedArray())
        val rr=BigInteger(1,rrBytes.reversedArray())
        assertEquals(key.modulus,n)
        assertEquals(BigInteger.ONE.shiftLeft(4096).mod(n),rr)
        assertEquals(BigInteger.ONE.shiftLeft(32).subtract(BigInteger.ONE),n.multiply(n0inv).mod(BigInteger.ONE.shiftLeft(32)))
        assertEquals(key.publicExponent.toInt(),packed.int)
    }
}
