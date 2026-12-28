package com.droiddeck.launcher.input

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager

internal object RemoteIdentity {
    private const val ALIAS = "droiddeck.remote.controller.tls"
    private const val STORE = "AndroidKeyStore"
    private val keys by lazy {
        KeyStore.getInstance(STORE).apply {
            load(null)
            if (!containsAlias(ALIAS)) {
                KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE).apply {
                    initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                        // Conscrypt passes a precomputed digest to the Android Keystore signer.
                        .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256,
                            KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512).build())
                    generateKeyPair()
                }
            }
        }
    }
    private val certificate by lazy { keys.getCertificate(ALIAS) as X509Certificate }
    private val key by lazy { keys.getKey(ALIAS, null) as PrivateKey }

    private object Identity : X509KeyManager {
        override fun getPrivateKey(alias: String) = key
        override fun getCertificateChain(alias: String) = arrayOf(certificate)
        override fun getClientAliases(type: String, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun getServerAliases(type: String, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun chooseClientAlias(types: Array<out String>, issuers: Array<out Principal>?, socket: Socket?) =
            ALIAS.takeIf { "EC" in types }
        override fun chooseServerAlias(type: String, issuers: Array<out Principal>?, socket: Socket?) =
            ALIAS.takeIf { type == "EC" }
    }

    // Self-signed identities are pinned after both screens show the same verification code.
    private object Peer : X509TrustManager {
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        override fun checkClientTrusted(chain: Array<out X509Certificate>, type: String) = checkPeer(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>, type: String) = checkPeer(chain)
        private fun checkPeer(chain: Array<out X509Certificate>) {
            if (chain.size != 1 || chain[0].publicKey.algorithm != "EC")
                throw java.security.cert.CertificateException()
            chain[0].verify(chain[0].publicKey)
        }
    }

    fun context(): SSLContext = SSLContext.getInstance("TLS").apply {
        init(arrayOf(Identity), arrayOf(Peer), null)
    }

    fun digest(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
    private fun ByteArray.hex() = joinToString("") { "%02X".format(it) }

    /** The peer's pinned name, and both devices' keys in an order that is the same on either side. */
    fun identify(socket: SSLSocket): Pair<String, ByteArray> {
        val peer = digest(socket.session.peerCertificates.first().publicKey.encoded)
        val local = digest(certificate.publicKey.encoded)
        return peer.hex() to if (socket.useClientMode) peer + local else local + peer
    }

    fun verification(keys: ByteArray, client: ByteArray, host: ByteArray) =
        digest(keys + client + host).hex().take(10).chunked(5).joinToString(" ")
}
