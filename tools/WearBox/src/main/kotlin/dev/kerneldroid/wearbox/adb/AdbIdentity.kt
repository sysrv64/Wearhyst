// SPDX-License-Identifier: Apache-2.0
// Copyright (c) 2026 WearBox contributors
//
// The app's ADB identity: an RSA-2048 key pair with a self-signed X.509
// certificate, persisted as PEM files next to the app's files directory.
//
// Wire compatibility notes (AOSP system/core/adb):
//   * The legacy AUTH token is already a 20-byte SHA-1 digest. adbd verifies
//     the PKCS#1 v1.5 SHA-1 DigestInfo without hashing the token again.
//   * The X.509 certificate is presented during the TLS 1.3 transport
//     handshake (tls_adb.cpp) and during pairing (pairing_connection); the
//     key pair is the same in both cases, exactly like adb's adbkey.

// Wearhyst adaptation of WearBox, Copyright (c) 2026 WearBox contributors (Apache-2.0).
package dev.kerneldroid.wearbox.adb

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.openssl.PEMKeyPair
import org.bouncycastle.openssl.PEMParser
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter
import org.bouncycastle.openssl.jcajce.JcaPEMWriter
import java.io.File
import java.io.InputStreamReader
import java.io.StringWriter
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import javax.crypto.Cipher
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.util.Date

/**
 * RSA-2048 ADB identity with a self-signed X.509 certificate.
 *
 * @param privateKey PKCS#8 RSA private key.
 * @param certificate self-signed X.509 certificate whose public key matches
 *   [privateKey].
 * @param deviceName human-readable "user@host" label, used when the public
 *   key is announced to a device (pairing PeerInfo / AUTH RSAPUBLICKEY).
 */
class AdbIdentity(
    val privateKey: PrivateKey,
    val certificate: X509Certificate,
    val deviceName: String,
) {
    val publicKey: RSAPublicKey = certificate.publicKey as RSAPublicKey

    /** ADB AUTH expects RSA PKCS#1 v1.5 over a SHA-1 DigestInfo containing
     * the supplied 20 bytes as the already-computed digest. */
    fun signToken(token: ByteArray): ByteArray {
        require(token.size == 20)
        val digestInfo = byteArrayOf(0x30,0x21,0x30,0x09,0x06,0x05,0x2b,0x0e,
            0x03,0x02,0x1a,0x05,0x00,0x04,0x14) + token
        return Cipher.getInstance("RSA/ECB/PKCS1Padding").run {
            init(Cipher.ENCRYPT_MODE,privateKey)
            doFinal(digestInfo)
        }
    }

    companion object {
        private const val KEY_SIZE = 2048
        private const val VALIDITY_YEARS = 10L
        private const val CERT_CN = "adb"

        private const val PRIVATE_KEY_FILE = "adb_identity_pkcs8.pem"
        private const val CERTIFICATE_FILE = "adb_identity_cert.pem"
        private const val PUB_KEY_FILE = "adb_identity_pubkey"
        private const val DEVICE_NAME_FILE = "adb_identity_name"

        /** Loads the identity from [dir] or generates and persists a new one
         *  (like adb's ~/.android/adbkey on first run). */
        fun loadOrCreate(dir: File): AdbIdentity {
            val keyFile = File(dir, PRIVATE_KEY_FILE)
            val certFile = File(dir, CERTIFICATE_FILE)
            val nameFile = File(dir, DEVICE_NAME_FILE)
            if (keyFile.isFile && certFile.isFile) {
                return AdbIdentity(
                    privateKey = parsePrivateKeyPem(keyFile.readBytes()),
                    certificate = parseCertificatePem(certFile.readBytes()),
                    deviceName = nameFile.readText().trim().ifBlank { defaultDeviceName() },
                )
            }
            val identity = generate()
            dir.mkdirs()
            keyFile.writeBytes(identity.privateKeyPem())
            certFile.writeBytes(identity.certificatePem())
            nameFile.writeText(identity.deviceName)
            return identity
        }

        /** Generates a fresh RSA-2048 identity with a 10-year self-signed certificate. */
        fun generate(): AdbIdentity {
            val keyPair: KeyPair = KeyPairGenerator.getInstance("RSA").apply {
                initialize(KEY_SIZE, SecureRandom())
            }.generateKeyPair()

            val now = System.currentTimeMillis()
            val subject = X500Name("CN=$CERT_CN")
            val builder = JcaX509v3CertificateBuilder(
                subject,
                BigInteger(160, SecureRandom()),
                Date(now - 24L * 3600 * 1000),
                Date(now + VALIDITY_YEARS * 365L * 24 * 3600 * 1000),
                subject,
                keyPair.public,
            )
            builder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
            builder.addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature))
            val signer = JcaContentSignerBuilder("SHA256withRSA").build(keyPair.private)
            val certificate = JcaX509CertificateConverter().getCertificate(builder.build(signer))

            return AdbIdentity(
                privateKey = keyPair.private,
                certificate = certificate,
                deviceName = defaultDeviceName(),
            )
        }

        /** "user@host" like adb's get_user_info; overridable, falls back gracefully. */
        fun defaultDeviceName(): String {
            val userName = System.getProperty("user.name")
                ?: System.getenv("USER")
                ?: "wearbox"
            val hostName = System.getenv("HOSTNAME")
                ?: System.getenv("COMPUTERNAME")
                ?: "phone"
            return "$userName@$hostName"
        }

        /** PKCS#8 PEM ("-----BEGIN PRIVATE KEY-----"). */
        fun parsePrivateKeyPem(pem: ByteArray): PrivateKey =
            pem.inputStream().bufferedReader().use { reader ->
                PEMParser(reader).use { parser ->
                    val keyPair = parser.readObject() as PEMKeyPair
                    JcaPEMKeyConverter().getPrivateKey(keyPair.privateKeyInfo)
                }
            }

        /** X.509 PEM ("-----BEGIN CERTIFICATE-----"). */
        fun parseCertificatePem(pem: ByteArray): X509Certificate =
            pem.inputStream().bufferedReader().use { reader ->
                PEMParser(reader).use { parser ->
                    val holder = parser.readObject() as org.bouncycastle.cert.X509CertificateHolder
                    JcaX509CertificateConverter().getCertificate(holder)
                }
            }

        /** RSA-2048 public-key fingerprint for the RSAPublicKeySpec (adbd auth). */
        fun fingerprintOf(publicKey: RSAPublicKey): String {
            val bytes = BigInteger.valueOf(publicKey.publicExponent.toLong()).toByteArray()
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}

private fun AdbIdentity.privateKeyPem(): ByteArray =
    StringWriter().use { sw ->
        JcaPEMWriter(sw).use { it.writeObject(privateKey) }
        sw.toString().toByteArray()
    }

private fun AdbIdentity.certificatePem(): ByteArray =
    StringWriter().use { sw ->
        JcaPEMWriter(sw).use { it.writeObject(certificate) }
        sw.toString().toByteArray()
    }