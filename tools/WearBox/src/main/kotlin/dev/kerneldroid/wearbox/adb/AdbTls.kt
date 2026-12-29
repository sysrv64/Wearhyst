// Wearhyst adaptation of WearBox, Copyright (c) 2026 WearBox contributors (Apache-2.0).
package dev.kerneldroid.wearbox.adb

import android.os.Build
import android.util.Log
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.Provider
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

private const val TAG = "WearBox-TLS"

object AdbTls {

    const val EXPORTED_KEY_LABEL = "adb-label\u0000"
    const val EXPORT_KEY_SIZE = 64
    private const val CLIENT_ALIAS = "adb-client-key"

    fun newSslContext(privateKey: PrivateKey, certificate: X509Certificate): SSLContext {
        val context = SSLContext.getInstance("TLSv1.3", org.conscrypt.Conscrypt.newProvider())
        context.init(
            arrayOf<KeyManager>(newClientKeyManager(privateKey, certificate)),
            arrayOf(allAcceptingTrustManager()),
            SecureRandom(),
        )
        return context
    }

    @Throws(SSLException::class)
    fun exportKeyingMaterial(sslSocket: SSLSocket, length: Int): ByteArray {
        return requireNotNull(org.conscrypt.Conscrypt.exportKeyingMaterial(sslSocket, EXPORTED_KEY_LABEL, null, length))
    }

    private fun newClientKeyManager(privateKey: PrivateKey, certificate: X509Certificate): X509ExtendedKeyManager {
        return object : X509ExtendedKeyManager() {
            override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String> {
                return if (supportsRsa(keyType)) arrayOf(CLIENT_ALIAS) else emptyArray()
            }

            override fun chooseClientAlias(
                keyTypes: Array<out String>?,
                issuers: Array<out Principal>?,
                socket: Socket?,
            ): String? {
                return if (keyTypes.isNullOrEmpty() || keyTypes.any(::supportsRsa)) CLIENT_ALIAS else null
            }

            override fun chooseEngineClientAlias(
                keyTypes: Array<out String>?,
                issuers: Array<out Principal>?,
                engine: SSLEngine?,
            ): String? = chooseClientAlias(keyTypes, issuers, null)

            override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

            override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null

            override fun getCertificateChain(alias: String?): Array<X509Certificate>? {
                return if (alias == CLIENT_ALIAS) arrayOf(certificate) else null
            }

            override fun getPrivateKey(alias: String?): PrivateKey? {
                return if (alias == CLIENT_ALIAS) privateKey else null
            }
        }
    }

    private fun supportsRsa(keyType: String?): Boolean {
        if (keyType == null) return true
        return keyType.uppercase(Locale.US).contains("RSA")
    }

    private fun allAcceptingTrustManager(): X509TrustManager {
        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
    }

}
